package app.hihu

import android.os.SystemClock
import app.hihu.state.Log
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ShuffleOrder.DefaultShuffleOrder
import app.hihu.state.EXTRA_LIVE
import app.hihu.state.SleepTimer
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest

/**
 * Lets each song fade into the next as it ends, over the [seconds] the user picked (0 is off), on
 * two players taking turns. The one playing keeps its song to the end while it fades out; the
 * other starts the next song from its beginning, fading in, and takes over the session, the queue
 * and all that follows the player as it starts. No song ever moves from one player to the other,
 * so there is no seam. Manual skips, the last song, repeat-one, broadcasts and a sleep timer that
 * ends with the song do not fade.
 */
@OptIn(UnstableApi::class)
internal class Crossfade(
    private val players: Players,
    private val normalizer: Normalizer,
    private val seconds: StateFlow<Int>,
    private val sleepTimer: SleepTimer,
    /** Where a long track [id] was left, to pick it up there, or null to start it from the top. */
    private val resumeAt: (id: String) -> Long?,
) {
    /** What the crossfade needs of the player service. Call all of it on the player's thread. */
    interface Players {
        /** The player the session holds now. */
        val active: ExoPlayer

        /** The other player, made the first time it is asked for. */
        fun standby(): ExoPlayer

        /** Lets go of the other player, when crossfade is turned off. */
        fun releaseStandby()

        /** Makes [next], the other player, the one the session holds, with the audio focus. */
        fun takeOver(next: ExoPlayer)
    }

    /** Watches the song playing for as long as it is called; run it in a job and cancel that to stop. */
    suspend fun run() {
        seconds.collectLatest { length ->
            if (length <= 0) {
                players.releaseStandby()
                return@collectLatest
            }
            val span = length * MS_PER_SECOND
            while (true) {
                delay(WATCH_MS)
                val startAt = startPoint(span) ?: continue
                fade(span, startAt)
            }
        }
    }

    /**
     * Where in the song playing the fade should start, once it is close enough to get the next
     * song ready on the other player, or null when this song is not to fade into the next.
     */
    private fun startPoint(span: Long): Long? {
        val player = players.active
        if (!player.playWhenReady || player.playbackState != Player.STATE_READY) return null
        if (player.repeatMode == Player.REPEAT_MODE_ONE || !player.hasNextMediaItem()) return null
        val item = player.currentMediaItem ?: return null
        if (player.isCurrentMediaItemLive || live(item)) return null
        // With repeat-all on a one-song queue the next song is this one, played again from the start.
        if (player.nextMediaItemIndex == player.currentMediaItemIndex) return null
        if (live(player.getMediaItemAt(player.nextMediaItemIndex))) return null
        val duration = player.duration.takeIf { it != C.TIME_UNSET } ?: return null
        if (duration < span * 2) return null
        val left = duration - player.currentPosition
        if (left > span + PREPARE_MS || left < span) return null
        // The sleep timer fades the music out itself, and pauses before the next song would play.
        if (sleepTimer.atEndOfSong.value || sleepTimer.atChapterEnd.value != null) return null
        val endsAt = sleepTimer.endsAt.value
        if (endsAt != null && endsAt - SystemClock.elapsedRealtime() < left) return null
        return duration - span
    }

    /**
     * Gets the next song ready on the other player, then at [startAt] starts it, hands it the
     * session with the whole queue, and fades the old song out on its own player over [span]
     * while the new one comes up. Whichever way it ends, the player left out is emptied and the
     * volume is whole again.
     */
    private suspend fun fade(span: Long, startAt: Long) {
        val old = players.active
        val item = old.currentMediaItem ?: return
        val index = old.currentMediaItemIndex
        val nextIndex = old.nextMediaItemIndex
        val nextItem = old.getMediaItemAt(nextIndex)
        val next = players.standby()
        val from = resumeAt(nextItem.mediaId) ?: 0L
        var handedOver = false
        try {
            // Held until the fade starts: a player that took a turn before still wants to play,
            // and would start the song silently while it gets ready, cutting off its beginning.
            next.playWhenReady = false
            next.volume = 0f
            next.repeatMode = Player.REPEAT_MODE_OFF
            next.shuffleModeEnabled = false
            next.setMediaItem(nextItem, from)
            next.prepare()
            fun moved() = !old.playWhenReady || old.currentMediaItemIndex != index || old.currentMediaItem != item
            while (true) {
                if (moved()) return
                val gap = startAt - old.currentPosition
                if (gap <= 0) break
                delay(gap.coerceIn(MIN_STEP_MS, WATCH_MS))
            }
            if (next.playbackState != Player.STATE_READY) {
                Log.i(TAG, "playback: crossfade skipped, the next song was not ready")
                return
            }
            // The queue may have changed since: the song is to fade only into the one made ready.
            if (!old.hasNextMediaItem() || old.nextMediaItemIndex != nextIndex || old.getMediaItemAt(nextIndex) != nextItem) {
                Log.i(TAG, "playback: crossfade skipped, the queue changed")
                return
            }
            copyQueue(old, next, nextIndex)
            // The old song's own volume, without the fades, which it keeps following as they move.
            val gain = normalizer.gain
            fun fades() = normalizer.fade(Normalizer.Fade.Sleep) * normalizer.fade(Normalizer.Fade.Pause)
            players.takeOver(next)
            handedOver = true
            // Only once the normalizer follows the new player: set before, it would silence the old
            // song for as long as the handover takes, a gap heard as a jolt.
            normalizer.setFade(Normalizer.Fade.Crossfade, 0f)
            old.volume = gain * fades()
            // The old player only finishes its song now: nothing comes after it there.
            old.repeatMode = Player.REPEAT_MODE_OFF
            old.shuffleModeEnabled = false
            old.removeMediaItems(index + 1, old.mediaItemCount)
            old.removeMediaItems(0, index)
            next.play()
            val began = SystemClock.elapsedRealtime()
            // How long the new song has been heard: its fade follows that, not its position, so
            // time spent loading does not cut its start short and a seek in it does not undo it.
            var heard = 0L
            var lastStep = began
            Log.i(TAG, "playback: crossfade started over ${span / MS_PER_SECOND} s")
            while (true) {
                delay(STEP_MS)
                val now = SystemClock.elapsedRealtime()
                val passed = now - began
                if (next.isPlaying) heard += now - lastStep
                lastStep = now
                val out = (passed.toFloat() / span).coerceIn(0f, 1f)
                old.volume = gain * fades() * outCurve(out)
                if (!next.playWhenReady || next.currentMediaItem != nextItem) {
                    Log.i(TAG, "playback: crossfade cancelled")
                    return
                }
                val into = (heard.toFloat() / span).coerceIn(0f, 1f)
                normalizer.setFade(Normalizer.Fade.Crossfade, inCurve(into))
                val oldDone = out >= 1f || old.playbackState == Player.STATE_ENDED
                if (oldDone && (into >= 1f || passed > span + LOAD_WAIT_MS)) return
            }
        } finally {
            // The player left out is emptied: the old one once handed over, else the one made ready.
            val idle = if (handedOver) old else next
            runCatching {
                idle.playWhenReady = false
                idle.stop()
                idle.clearMediaItems()
            }
            normalizer.setFade(Normalizer.Fade.Crossfade, 1f)
        }
    }

    /**
     * Gives [next], which holds only the song at [nextIndex] of [old]'s queue, the rest of that
     * queue around it, and the same repeat, shuffle and shuffled order, without stopping its song.
     */
    private fun copyQueue(old: ExoPlayer, next: ExoPlayer, nextIndex: Int) {
        val all = (0 until old.mediaItemCount).map(old::getMediaItemAt)
        next.addMediaItems(0, all.subList(0, nextIndex))
        next.addMediaItems(all.subList(nextIndex + 1, all.size))
        next.repeatMode = old.repeatMode
        if (old.shuffleModeEnabled) {
            next.setShuffleOrder(DefaultShuffleOrder(shuffledOrder(old.currentTimeline), SystemClock.elapsedRealtime()))
            next.shuffleModeEnabled = true
        }
    }

    /** The order [timeline]'s songs play in with shuffle on, by their place in the queue. */
    private fun shuffledOrder(timeline: Timeline): IntArray {
        val order = ArrayList<Int>(timeline.windowCount)
        var at = timeline.getFirstWindowIndex(true)
        while (at != C.INDEX_UNSET && order.size < timeline.windowCount) {
            order += at
            at = timeline.getNextWindowIndex(at, Player.REPEAT_MODE_OFF, true)
        }
        return order.toIntArray()
    }

    /**
     * The new song's volume [t] of the way into the fade, on an equal-power curve: it is clearly
     * heard from its first second (at half its volume a third of the way in), not held back to the end.
     */
    private fun inCurve(t: Float): Float = sin(t * HALF_PI)

    /** The old song's volume [t] of the way into the fade, the mirror of [inCurve], so the two add up to the same loudness. */
    private fun outCurve(t: Float): Float = cos(t * HALF_PI)

    private fun live(item: MediaItem): Boolean = item.mediaMetadata.extras?.getBoolean(EXTRA_LIVE) == true

    private companion object {
        const val TAG = "Hihu"
        const val MS_PER_SECOND = 1000L
        // How often the song's position is looked at before a fade.
        const val WATCH_MS = 250L
        // How early the other player starts loading the next song.
        const val PREPARE_MS = 5_000L
        const val MIN_STEP_MS = 5L
        // How often the volumes move during a fade.
        const val STEP_MS = 25L
        // How long past the fade the new song may still be loading before it comes up at once.
        const val LOAD_WAIT_MS = 5_000L
        const val HALF_PI = (PI / 2).toFloat()
    }
}
