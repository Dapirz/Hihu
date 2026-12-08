package app.hihu.state

import android.os.SystemClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Pauses the music after a set time, or at the end of the song playing. The timed one waits on a
 * coroutine; the end of the song is left to the player, which [atEndOfSong] tells to stop there.
 */
class SleepTimer(private val playback: Playback, private val scope: CoroutineScope) {
    private val _endsAt = MutableStateFlow<Long?>(null)

    /** When the music pauses, in [SystemClock.elapsedRealtime] time; null with no timer set. */
    val endsAt: StateFlow<Long?> = _endsAt.asStateFlow()

    private val _atEndOfSong = MutableStateFlow(false)

    /** Whether the music pauses once the song playing ends. The player service reads it. */
    val atEndOfSong: StateFlow<Boolean> = _atEndOfSong.asStateFlow()

    private var job: Job? = null

    /** Pauses the music [minutes] from now, in place of any timer set before. */
    fun start(minutes: Int) {
        cancel()
        val wait = minutes * MINUTE_MS
        _endsAt.value = SystemClock.elapsedRealtime() + wait
        job = scope.launch {
            delay(wait)
            _endsAt.value = null
            playback.pause()
        }
    }

    /** Pauses the music when the song playing ends, in place of any timer set before. */
    fun endOfSong() {
        cancel()
        _atEndOfSong.value = true
    }

    fun cancel() {
        job?.cancel()
        job = null
        _endsAt.value = null
        _atEndOfSong.value = false
    }

    /** Called by the player service once it paused at the end of the song: the timer is spent. */
    fun ended() {
        _atEndOfSong.value = false
    }

    private companion object {
        const val MINUTE_MS = 60_000L
    }
}
