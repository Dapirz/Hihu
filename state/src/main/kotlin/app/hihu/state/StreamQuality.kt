package app.hihu.state

import app.hihu.music.AudioQuality
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * The quality each streamed song opens in: the one Settings give for the network in use, unless
 * the user picked another for the song playing, from the player. A pick holds for that song only,
 * through seeks and repeats, and goes as soon as another song plays; Settings never change.
 * A song keeps the quality it first opened in while it plays, so a seek after the network or
 * Settings change reads the same stream the player has mapped, not another one.
 */
class StreamQuality(
    private val playback: Playback,
    /** The quality Settings give for the network in use now, Wi-Fi or mobile data. */
    private val default: () -> AudioQuality,
    scope: CoroutineScope,
) {
    private class Pick(val uri: String, val quality: AudioQuality)

    /** Read on the player's loading thread, written on the main one. */
    @Volatile
    private var pick: Pick? = null

    /**
     * The quality each song opened in, held while it plays and the next one loads ahead; read
     * and written on the loading thread, cleared on the main one.
     */
    private val held = object : LinkedHashMap<String, AudioQuality>() {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, AudioQuality>) = size > KEEP
    }

    private val _opened = MutableStateFlow<Map<String, AudioQuality>>(emptyMap())

    /**
     * The quality each song streamed lately was opened in, by song URI. A song played from a
     * download or from the phone opens no stream, so it is not here.
     */
    val opened: StateFlow<Map<String, AudioQuality>> = _opened.asStateFlow()

    init {
        scope.launch {
            playback.state.map { it.song?.uri }.distinctUntilChanged().collect { uri ->
                if (uri != pick?.uri) pick = null
                // A song played again later opens in the quality of that time.
                synchronized(held) { held.keys.retainAll(setOfNotNull(uri)) }
            }
        }
    }

    /** The quality to open [uri] in, noted for the player's label. Called on the player's loading thread. */
    fun resolving(uri: String): AudioQuality {
        val quality = pick?.takeIf { it.uri == uri }?.quality ?: synchronized(held) { held.getOrPut(uri, default) }
        // Newest last, so the oldest are the ones that go.
        _opened.update { last -> (last - uri + (uri to quality)).entries.toList().takeLast(KEEP).associate { it.key to it.value } }
        return quality
    }

    /** Opens the song playing again in [quality], where it is. Settings stay as they are. */
    fun choose(quality: AudioQuality) {
        val uri = playback.state.value.song?.uri ?: return
        pick = Pick(uri, quality)
        synchronized(held) { held[uri] = quality }
        playback.reopen()
    }

    private companion object {
        /** The playing song and the next one opened ahead of it, with room to spare. */
        const val KEEP = 8
    }
}
