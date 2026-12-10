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
 * Pauses the music after a set time, at the end of the song playing, or at the end of a chapter
 * of it. The timed one waits on a coroutine; the end of the song is left to the player, which
 * [atEndOfSong] tells to stop there, and the end of a chapter to the player service, which
 * watches the position for [atChapterEnd].
 */
class SleepTimer(private val playback: Playback, private val scope: CoroutineScope) {
    private val _endsAt = MutableStateFlow<Long?>(null)

    /** When the music pauses, in [SystemClock.elapsedRealtime] time; null with no timer set. */
    val endsAt: StateFlow<Long?> = _endsAt.asStateFlow()

    private val _atEndOfSong = MutableStateFlow(false)

    /** Whether the music pauses once the song playing ends. The player service reads it. */
    val atEndOfSong: StateFlow<Boolean> = _atEndOfSong.asStateFlow()

    private val _atChapterEnd = MutableStateFlow<ChapterStop?>(null)

    /** Where in which song the music pauses, at the end of a chapter; the player service reads it. */
    val atChapterEnd: StateFlow<ChapterStop?> = _atChapterEnd.asStateFlow()

    /** A pause at [positionMs] into the song [songId]; another song playing first lets it go. */
    data class ChapterStop(val songId: String, val positionMs: Long)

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

    /** Pauses the music when song [songId] reaches [positionMs], the end of its chapter playing. */
    fun endOfChapter(songId: String, positionMs: Long) {
        cancel()
        _atChapterEnd.value = ChapterStop(songId, positionMs)
    }

    fun cancel() {
        job?.cancel()
        job = null
        _endsAt.value = null
        _atEndOfSong.value = false
        _atChapterEnd.value = null
    }

    /** Called by the player service once it paused at the end of the song or chapter: the timer is spent. */
    fun ended() {
        _atEndOfSong.value = false
        _atChapterEnd.value = null
    }

    private companion object {
        const val MINUTE_MS = 60_000L
    }
}
