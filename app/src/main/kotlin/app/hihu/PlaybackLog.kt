package app.hihu

import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import app.hihu.music.LiveStreams
import app.hihu.state.Log

/**
 * Logs when music plays, pauses, changes song or stops, and why, so a bug report shows what led
 * to a fault. A song is told apart only by its kind, never by what it is.
 */
internal class PlaybackLog : Player.Listener {
    override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
        val did = when (playWhenReady) {
            true -> "playing"
            false -> "paused"
        }
        val why = when (reason) {
            Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST -> "asked for"
            Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS -> "another app took the sound"
            Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_BECOMING_NOISY -> "headphones came off"
            Player.PLAY_WHEN_READY_CHANGE_REASON_REMOTE -> "asked from elsewhere"
            Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM -> "the song ended"
            Player.PLAY_WHEN_READY_CHANGE_REASON_SUPPRESSED_TOO_LONG -> "held back too long"
            else -> "reason $reason"
        }
        Log.i(TAG, "playback: $did ($why)")
    }

    override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
        if (mediaItem == null) return
        val why = when (reason) {
            Player.MEDIA_ITEM_TRANSITION_REASON_AUTO -> "next by itself"
            Player.MEDIA_ITEM_TRANSITION_REASON_SEEK -> "skipped"
            Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED -> "queue changed"
            Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT -> "repeat"
            else -> "reason $reason"
        }
        Log.i(TAG, "playback: new song ($why), ${kind(mediaItem)}")
    }

    override fun onPlaybackStateChanged(playbackState: Int) {
        when (playbackState) {
            Player.STATE_ENDED -> Log.i(TAG, "playback: ended")
            Player.STATE_IDLE -> Log.i(TAG, "playback: idle")
        }
    }

    private fun kind(item: MediaItem): String {
        val uri = item.localConfiguration?.uri ?: item.requestMetadata.mediaUri
        return when {
            uri == null -> "of unknown kind"
            LiveStreams.isLive(uri.toString()) -> "live"
            uri.scheme == YOUTUBE_SCHEME -> "from YouTube"
            else -> "file on the phone"
        }
    }

    private companion object {
        const val TAG = "Hihu"
        const val YOUTUBE_SCHEME = "hihu-yt"
    }
}
