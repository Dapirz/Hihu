package app.hihu.state

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import app.hihu.music.Song
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * The songs and artists the user asked never to hear again, newest first, kept in the database.
 * The radio, autoplay and Home's rows leave them out; a song the user picks from their own list
 * still plays. [onChange] hears each song hidden or shown again, after it is saved, and
 * [onArtistHidden] each artist hidden.
 */
class HiddenSongs(
    private val store: Store,
    private val scope: CoroutineScope,
    /** The names credited on a song, one per artist, to match against hidden artists. */
    private val names: (Song) -> List<String>,
    private val onArtistHidden: (rule: Rule) -> Unit = {},
    private val onChange: (song: Song, hidden: Boolean) -> Unit = { _, _ -> },
) {
    /** What is hidden at one moment: songs by id, and artists by name in lower case. */
    class Rule(val ids: Set<String>, val artists: Set<String>, private val names: (Song) -> List<String>) {
        /** Whether [song] is hidden, itself or through one of its artists. */
        fun hides(song: Song): Boolean =
            song.id in ids || (artists.isNotEmpty() && names(song).any { it.lowercase() in artists })
    }

    private val _artists = MutableStateFlow<List<String>>(emptyList())

    /** The hidden artists' names as they were credited, newest first. */
    val artists: StateFlow<List<String>> = _artists.asStateFlow()

    private val _rule = MutableStateFlow(Rule(emptySet(), emptySet(), names))

    /** What to leave out when filling a queue or a row; changes with every song or artist hidden. */
    val rule: StateFlow<Rule> = _rule.asStateFlow()

    private val _songs = MutableStateFlow<List<Song>>(emptyList())
    val songs: StateFlow<List<Song>> = _songs.asStateFlow()

    private val _ids = MutableStateFlow<Set<String>>(emptySet())

    /** The ids of [songs], read when filling a queue. */
    val ids: StateFlow<Set<String>> = _ids.asStateFlow()

    init {
        scope.launch {
            reload()
            reloadArtists()
        }
    }

    /** Hides every song credited to [name] from now on, and takes them out of what is queued. */
    fun hideArtist(name: String) {
        _rule.value = Rule(_rule.value.ids, _rule.value.artists + name.lowercase(), names)
        onArtistHidden(_rule.value)
        scope.launch {
            store.run { db ->
                val values = ContentValues().apply {
                    put("name", name)
                    put("hidden_at", System.currentTimeMillis())
                }
                db.insertWithOnConflict("hidden_artists", null, values, SQLiteDatabase.CONFLICT_IGNORE)
            }
            reloadArtists()
        }
    }

    /** Lets the artist [name] come up again. */
    fun showArtist(name: String) {
        _rule.value = Rule(_rule.value.ids, _rule.value.artists - name.lowercase(), names)
        scope.launch {
            store.run { db -> db.delete("hidden_artists", "name = ?", arrayOf(name)) }
            reloadArtists()
        }
    }

    private suspend fun reloadArtists() {
        val artists = store.run { db ->
            db.rawQuery("SELECT name FROM hidden_artists ORDER BY hidden_at DESC", null).all { it.getString(0) }
        }
        _artists.value = artists
        _rule.value = Rule(_ids.value, artists.mapTo(HashSet()) { it.lowercase() }, names)
    }

    /** Hides [song] from now on. */
    fun hide(song: Song) = change(song, hidden = true)

    /** Lets [song] come up again. */
    fun show(song: Song) = change(song, hidden = false)

    private fun change(song: Song, hidden: Boolean) {
        _ids.value = when (hidden) {
            true -> _ids.value + song.id
            false -> _ids.value - song.id
        }
        _rule.value = Rule(_ids.value, _rule.value.artists, names)
        scope.launch {
            store.transaction { db ->
                when (hidden) {
                    true -> {
                        db.putSong(song)
                        val values = ContentValues().apply {
                            put("song_id", song.id)
                            put("hidden_at", System.currentTimeMillis())
                        }
                        db.insertWithOnConflict("hidden_songs", null, values, SQLiteDatabase.CONFLICT_IGNORE)
                    }
                    false -> db.delete("hidden_songs", "song_id = ?", arrayOf(song.id))
                }
            }
            reload()
            onChange(song, hidden)
        }
    }

    private suspend fun reload() {
        val songs = store.run { db ->
            db.rawQuery(
                "SELECT $SONG_COLUMNS FROM hidden_songs h JOIN songs s ON s.id = h.song_id ORDER BY h.hidden_at DESC",
                null,
            ).all { it.readSong() }
        }
        _songs.value = songs
        _ids.value = songs.mapTo(HashSet(), Song::id)
        _rule.value = Rule(_ids.value, _rule.value.artists, names)
    }
}
