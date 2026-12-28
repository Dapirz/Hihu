package app.hihu

import android.os.SystemClock
import android.content.Context
import android.net.Uri
import app.hihu.state.Log
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import app.hihu.music.LiveStreams
import androidx.media3.common.Timeline
import app.hihu.music.KnownLoudness
import app.hihu.music.SongLoudness
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.pow

/**
 * Evens out the volume between songs: a song louder than the provider's target is turned down
 * by the difference, through the player's own volume; quieter songs play as they are, since
 * turning them up could clip. Each song's loudness is asked for once and kept on the device, so
 * a song played again, or downloaded and played offline, needs no request.
 */
class Normalizer(
    context: Context,
    private val source: SongLoudness,
    private val enabled: StateFlow<Boolean>,
    private val scope: CoroutineScope,
    /** Whether [uri]'s figure must stay even when the list is trimmed: a downloaded song plays offline. */
    private val keep: (uri: String) -> Boolean = { false },
) {
    private val known = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    // Songs being fetched, or that came back without a figure, in this run; not asked again.
    private val asked = Collections.synchronizedSet(HashSet<String>())

    // Songs the provider has no figure for, which play at full volume this run.
    private val noFigure = Collections.synchronizedSet(HashSet<String>())

    // When a song's figure last failed to come; asked again only after a while.
    private val failedAt = ConcurrentHashMap<String, Long>()

    private var player: Player? = null
    private var watching: Job? = null

    // The volume for the song playing from its loudness alone, before any fade.
    private var lastGain = FULL

    // How far each fade has turned the music down, by Fade.ordinal: 1 is not at all.
    private val fades = FloatArray(Fade.entries.size) { FULL }

    /**
     * Scales the volume by [value], from 0 up to 1 (as it is), for one [kind] of fade, on top of
     * the song's own volume and the other fades, so they never undo each other. Call it on the
     * player's thread.
     */
    fun setFade(kind: Fade, value: Float) {
        fades[kind.ordinal] = value.coerceIn(0f, FULL)
        player?.volume = volume
    }

    /**
     * Brings every fade back to 1, for a player service starting afresh: one that ended part way
     * through a fade leaves it here, since this outlives the service. Not on a crossfade's handover,
     * where the fades running carry on.
     */
    fun resetFades() {
        fades.fill(FULL)
        player?.volume = volume
    }

    /** How far [kind] has turned the music down now, 1 being not at all. */
    fun fade(kind: Fade): Float = fades[kind.ordinal]

    /** The volume for the song playing from its loudness alone, before any fade. */
    val gain: Float get() = lastGain

    /** The volume the player plays at now, with its fades. */
    val volume: Float get() = fades.fold(lastGain) { volume, fade -> volume * fade }

    /** What turns the music down for a while on top of a song's own volume. */
    enum class Fade {
        /** The sleep timer, before it pauses. */
        Sleep,

        /** A crossfade, bringing the next song in. */
        Crossfade,

        /** A pause or a play, so the music does not stop or start all at once. */
        Pause,
    }

    private val listener = object : Player.Listener {
        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) = refresh()

        override fun onTimelineChanged(timeline: Timeline, reason: Int) = refresh()
    }

    /** Starts setting [player]'s volume for each song it plays; [detach] stops it. */
    fun attach(player: Player) {
        this.player = player
        player.addListener(listener)
        watching = scope.launch { enabled.collect { refresh() } }
    }

    fun detach() {
        watching?.cancel()
        player?.removeListener(listener)
        player = null
    }

    /**
     * What is known of [uri]'s loudness: its figure as kept on the device, none when the provider
     * said it has none in this run, or unknown.
     */
    fun loudnessOf(uri: String): KnownLoudness = when {
        known.contains(uri) -> KnownLoudness.Figure(known.getFloat(uri, 0f))
        uri in noFigure -> KnownLoudness.None
        else -> KnownLoudness.Unknown
    }

    /**
     * Asks for [uri]'s loudness ahead of time, as for a song being downloaded, unless it is known.
     * A live broadcast has none, so it is not asked for.
     */
    fun prefetch(uri: String) {
        if (LiveStreams.isLive(uri) || known.contains(uri)) return
        val failed = failedAt[uri]
        if (failed != null && SystemClock.elapsedRealtime() - failed < RETRY_MS) return
        if (!asked.add(uri)) return
        scope.launch {
            val result = withContext(Dispatchers.IO) { runCatching { source.loudnessDb(uri) } }
            result.onFailure { Log.w(TAG, "volume: cannot read a song's loudness", it) }
            val db = result.getOrNull()
            when {
                db != null -> {
                    remember(uri, db.toFloat())
                    asked.remove(uri)
                }
                // No figure: full volume for it, not the volume of the song before.
                result.isSuccess -> noFigure += uri
                else -> {
                    failedAt[uri] = SystemClock.elapsedRealtime()
                    asked.remove(uri)
                }
            }
            if (uriOf(player?.currentMediaItem) == uri) refresh()
        }
    }

    /**
     * Keeps [db] for [uri]. At [MAX_KEPT] figures, enough of those of songs not downloaded are let
     * go to make room, any of them, since the file keeps no order; the rest stay known.
     */
    private fun remember(uri: String, db: Float) {
        val edit = known.edit().putFloat(uri, db)
        // The count is read once a run; copying every figure for each song would cost far more.
        val count = keptCount.takeIf { it >= 0 } ?: known.all.size
        keptCount = when (count >= MAX_KEPT) {
            // Counted again as it is trimmed, so the next song does not copy every figure once more.
            true -> {
                val all = known.all.keys
                val gone = all.asSequence().filterNot(keep).take(all.size - MAX_KEPT + 1).toList()
                gone.forEach(edit::remove)
                all.size - gone.size + if (uri in all) 0 else 1
            }
            false -> count + 1
        }
        edit.apply()
    }

    /** How many figures are kept, as last counted, or -1 before the first count of this run. */
    private var keptCount = -1

    /** Sets the volume for the song playing and, when on, asks ahead for it and the next one. */
    private fun refresh() {
        val player = player ?: return
        val current = uriOf(player.currentMediaItem)
        val gain = gain(current)
        if (gain != lastGain) Log.i(TAG, "volume: player volume ${"%.2f".format(gain)} for the song playing")
        lastGain = gain
        player.volume = volume
        // Off, the figures would go unused; asking for them costs data. A download still asks.
        if (!enabled.value) return
        current?.let(::prefetch)
        val next = player.nextMediaItemIndex
        if (next != androidx.media3.common.C.INDEX_UNSET) uriOf(player.getMediaItemAt(next))?.let(::prefetch)
    }

    /**
     * The player volume for [uri]: 1 when off or not too loud, lower for a loud song. While a
     * YouTube song's loudness is still on its way the volume stays where it was, since most songs
     * are mastered about as loud as the one before and jumping to full would blast its start.
     */
    private fun gain(uri: String?): Float {
        if (!enabled.value || uri == null || !source.knows(uri)) return FULL
        // A broadcast has no figure and is not normalized; it plays at full, as Song info says.
        if (LiveStreams.isLive(uri)) return FULL
        if (uri in noFigure || failedAt.containsKey(uri)) return FULL
        if (!known.contains(uri)) return lastGain
        val db = known.getFloat(uri, 0f)
        if (db <= 0f) return FULL
        return 10.0.pow(-db / DB_PER_TENFOLD).toFloat().coerceIn(MIN_GAIN, FULL)
    }

    private fun uriOf(item: MediaItem?): String? =
        (item?.localConfiguration?.uri ?: item?.requestMetadata?.mediaUri)?.let(Uri::toString)

    private companion object {
        const val TAG = "Hihu"
        const val FILE = "loudness"
        const val FULL = 1f
        // A very loud master is still turned down by no more than 20 dB.
        const val MIN_GAIN = 0.1f
        // Amplitude changes tenfold every 20 dB.
        const val DB_PER_TENFOLD = 20.0
        const val RETRY_MS = 10 * 60_000L
        const val MAX_KEPT = 5000
    }
}
