package app.hihu.state

import app.hihu.music.Song
import java.time.LocalDate
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The songs kept on the phone from streaming, so they play with no network. */
fun interface KeptStreams {
    /** The URIs of the songs kept whole. Blocks, so callers run it off the main thread. */
    fun keptUris(): Set<String>
}

/**
 * The lists Hihu makes on its own for the library: the songs kept from streaming, which play
 * offline, and the songs heard longest lately. Each is read again when its page opens.
 */
class AutoLists(
    private val store: Store,
    private val kept: KeptStreams,
    private val hidden: StateFlow<HiddenSongs.Rule>,
    private val scope: CoroutineScope,
) {
    private val _cached = MutableStateFlow<List<Song>?>(null)

    /** The songs kept from streaming, played most lately first; null until read. */
    val cached: StateFlow<List<Song>?> = _cached.asStateFlow()

    private val _top = MutableStateFlow<List<Song>?>(null)

    /** The [TOP] songs heard longest in the last [TOP_DAYS] days, longest first; null until read. */
    val top: StateFlow<List<Song>?> = _top.asStateFlow()

    private var cachedJob: Job? = null
    private var topJob: Job? = null

    fun loadCached() {
        cachedJob?.cancel()
        cachedJob = scope.launch {
            val uris = withContext(Dispatchers.IO) { kept.keptUris() }
            if (uris.isEmpty()) {
                _cached.value = emptyList()
                return@launch
            }
            // Only songs Hihu has a row for can be shown; every song played gets one.
            val songs = store.run { db ->
                uris.chunked(QUERY_ARGS).flatMap { part ->
                    db.rawQuery(
                        """
                        SELECT $SONG_COLUMNS FROM songs s
                        LEFT JOIN (SELECT song_id, MAX(played_at) AS last FROM history GROUP BY song_id) h ON h.song_id = s.id
                        WHERE s.uri IN (${part.joinToString(",") { "?" }})
                        ORDER BY h.last DESC
                        """,
                        part.toTypedArray(),
                    ).all { it.readSong() }
                }
            }
            _cached.value = songs.distinctBy(Song::uri).filterNot(hidden.value::hides)
        }
    }

    fun loadTop() {
        topJob?.cancel()
        topJob = scope.launch {
            val from = LocalDate.now().toEpochDay() - TOP_DAYS + 1
            val songs = store.run { db ->
                db.rawQuery(
                    """
                    SELECT $SONG_COLUMNS FROM songs s
                    JOIN (SELECT song_id, SUM(ms) AS total FROM listening WHERE day >= ? GROUP BY song_id) l ON l.song_id = s.id
                    ORDER BY l.total DESC LIMIT ${TOP + TOP_SPARE}
                    """,
                    arrayOf(from.toString()),
                ).all { it.readSong() }
            }
            _top.value = songs.filterNot(hidden.value::hides).take(TOP)
        }
    }

    private companion object {
        const val TOP = 50
        const val TOP_DAYS = 90L
        /** A few more read than shown, so hidden songs left out still leave a full list. */
        const val TOP_SPARE = 20
        /** SQLite's limit on arguments to one query is 999 on older phones. */
        const val QUERY_ARGS = 500
    }
}
