package app.hihu.state

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import android.util.Log
import android.util.LruCache
import app.hihu.music.Chapter
import app.hihu.music.ChapterSource
import app.hihu.music.Song
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** The chapters of the song playing, by its id; [chapters] is empty while unknown or when it has none. */
data class ChaptersState(val songId: String? = null, val chapters: List<Chapter> = emptyList()) {
    /** The index of the chapter playing at [positionMs], or -1 with no chapters. */
    fun indexAt(positionMs: Long): Int = chapters.indexOfLast { it.startMs <= positionMs }
        .let { if (it < 0 && chapters.isNotEmpty()) 0 else it }

    /** Where the chapter at [index] ends: the next one's start, or [durationMs] for the last. */
    fun endOf(index: Int, durationMs: Long): Long = chapters.getOrNull(index + 1)?.startMs ?: durationMs
}

/**
 * Finds the chapters of the song playing, only for tracks of at least [MIN_LENGTH_MS] and only
 * while the player shows ([setVisible]). Each song is asked for once; a song played again, with
 * chapters or without, comes from memory. A downloaded song's chapters are kept in the database
 * ([keep]), so they show offline too.
 */
class SongChapters(
    private val source: ChapterSource,
    private val playback: Playback,
    private val store: Store,
    private val scope: CoroutineScope,
) {
    private val _state = MutableStateFlow(ChaptersState())
    val state: StateFlow<ChaptersState> = _state.asStateFlow()

    private val cache = LruCache<String, List<Chapter>>(MAX_CACHED)
    private val shown = MutableStateFlow(false)
    private var job: Job? = null

    init {
        scope.launch {
            val playing = playback.state.map { it.song to it.durationMs }
                .distinctUntilChanged { a, b -> a.first?.id == b.first?.id && a.second == b.second }
            combine(playing, shown) { p, on -> Triple(p.first, p.second, on) }.collect { (song, durationMs, on) ->
                if (song?.id != _state.value.songId) {
                    job?.cancel()
                    _state.value = ChaptersState(song?.id, song?.id?.let { cache.get(it) }.orEmpty())
                }
                if (on && song != null && cache.get(song.id) == null && job?.isActive != true) load(song, durationMs)
            }
        }
    }

    /** Tells whether the player is on screen; chapters are only looked for while it is. */
    fun setVisible(visible: Boolean) {
        shown.value = visible
    }

    private fun load(song: Song, durationMs: Long) {
        val length = maxOf(song.durationMs, durationMs)
        if (song.live || length < MIN_LENGTH_MS) return
        job = scope.launch {
            val chapters = try {
                savedOf(song.id) ?: source.chapters(song)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "chapters: cannot fetch for ${song.id}", e)
                return@launch
            }
            cache.put(song.id, chapters)
            if (_state.value.songId == song.id) _state.value = ChaptersState(song.id, chapters)
        }
    }

    /**
     * Keeps the chapters of the downloaded [song], fetched now if need be. A short track keeps none,
     * and so does one of unknown length, most often a short one from a feed: fetching each of those
     * would hold up the other downloads' extras.
     */
    suspend fun keep(song: Song) {
        if (song.live || song.durationMs < MIN_LENGTH_MS) return
        if (savedOf(song.id) != null) return
        val chapters = cache.get(song.id) ?: source.chapters(song)
        store.run { db ->
            db.insertWithOnConflict(
                "saved_chapters",
                null,
                ContentValues().apply {
                    put("song_id", song.id)
                    put("chapters", chapters.joinToString("\n") { "${it.startMs}\t${it.title.replace(LINE_BREAK, " ")}" })
                    put("saved_at", System.currentTimeMillis())
                },
                SQLiteDatabase.CONFLICT_REPLACE,
            )
        }
    }

    /** Lets go of the kept chapters of the song [songId], once its download is removed. */
    suspend fun forget(songId: String) {
        store.run { db -> db.delete("saved_chapters", "song_id = ?", arrayOf(songId)) }
    }

    /** Lets go of the kept chapters of every song but [songIds], the ones still downloaded. */
    suspend fun forgetAllBut(songIds: Set<String>) {
        store.transaction { db ->
            val kept = db.rawQuery("SELECT song_id FROM saved_chapters", null).all { it.getString(0) }
            kept.filterNot { it in songIds }.forEach { db.delete("saved_chapters", "song_id = ?", arrayOf(it)) }
        }
    }

    /** The chapters kept for [songId], none included, or null when nothing is kept. */
    private suspend fun savedOf(songId: String): List<Chapter>? = store.run { db ->
        db.rawQuery("SELECT chapters FROM saved_chapters WHERE song_id = ?", arrayOf(songId)).all { row ->
            row.getString(0).lineSequence().mapNotNull { line ->
                val tab = line.indexOf('\t')
                if (tab < 0) return@mapNotNull null
                line.substring(0, tab).toLongOrNull()?.let { Chapter(it, line.substring(tab + 1)) }
            }.toList()
        }.firstOrNull()
    }

    private companion object {
        const val TAG = "Hihu"
        const val MAX_CACHED = 50
        /** Shorter tracks are taken to be songs, which have no chapters worth looking for. */
        const val MIN_LENGTH_MS = 8 * 60_000L
        /** Anything that would split a kept title over lines, as they are read back line by line. */
        val LINE_BREAK = Regex("[\r\n]")
    }
}
