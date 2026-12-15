package app.hihu.state

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import android.util.Log
import android.util.LruCache
import app.hihu.music.LyricLine
import app.hihu.music.Lyrics
import app.hihu.music.LyricsProvider
import app.hihu.music.Song
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The lyrics of the song playing now, and how fetching them is going. [offsetMs] moves synced
 * lines for this song: positive shows each line that much later, negative earlier.
 */
data class LyricsState(
    val songId: String? = null,
    val lyrics: Lyrics? = null,
    val loading: Boolean = false,
    val failed: Boolean = false,
    val offsetMs: Long = 0,
    /** The lyrics again in Latin letters, when some of them are in another script. */
    val latin: LyricsLatin? = null,
)

/**
 * Fetches the lyrics of the song playing, but only while something shows them ([setVisible]): the
 * lyrics, or the lyric line in the player when it is turned on. So nothing about songs whose
 * lyrics are never shown leaves the phone. Each song is fetched
 * once; a song played again comes from memory, and so does finding none. The timing the user
 * sets for a song's synced lines with [shift] is kept in the database and comes back with it.
 * Japanese lyrics fetch the dictionary of [japanese] once, the first time they show while
 * [latinOn] is set; their lines have no Latin letters until it is here. Word times are only
 * looked for while [wordsOn] is set; [source] has to heed it as well.
 */
class SongLyrics(
    private val source: LyricsProvider,
    private val playback: Playback,
    private val store: Store,
    private val japanese: JapaneseReadings,
    private val latinOn: StateFlow<Boolean>,
    private val wordsOn: StateFlow<Boolean>,
    private val scope: CoroutineScope,
) {
    private val _state = MutableStateFlow(LyricsState())
    val state: StateFlow<LyricsState> = _state.asStateFlow()

    private val cache = LruCache<String, Found>(MAX_CACHED)
    private var job: Job? = null
    private var saving: Job? = null
    private var preparing: Job? = null
    @Volatile private var failedAt = 0L

    /**
     * Lyrics found for a song, or none. Their Latin lines are worked out once, and once more when
     * the Japanese dictionary arrived after; [latinOf] does that.
     */
    private class Found(val lyrics: Lyrics?) {
        var latin: LyricsLatin? = null
        var latinDone = false
        var withDictionary = false
        val needsDictionary: Boolean by lazy { LyricsLatinizer.needsJapaneseDictionary(lyrics) }
    }

    /**
     * The Latin lines of [found], worked out now if not yet, or again with the dictionary since
     * come. The dictionary is only loaded while Latin letters are on, as nothing shows them otherwise.
     */
    private suspend fun latinOf(found: Found): LyricsLatin? = withContext(Dispatchers.Default) {
        synchronized(found) {
            val wanted = found.needsDictionary && latinOn.value && japanese.ready
            if (!found.latinDone || (wanted && !found.withDictionary)) {
                val reader = if (wanted) japanese.reader() else null
                found.latin = LyricsLatinizer.of(found.lyrics, reader ?: { null })
                found.withDictionary = reader != null
                found.latinDone = true
            }
            found.latin
        }
    }

    /**
     * Fetches the Japanese dictionary for the lyrics shown, when they need it and Latin letters are
     * on, then writes the Latin lines of the lyrics shown by then again. A failed fetch is not
     * tried again for [RETRY_AFTER_MS], so a song change does not start it over and over.
     */
    private fun prepareDictionary() {
        val found = _state.value.songId?.let { cache.get(it) } ?: return
        if (!latinOn.value || !found.needsDictionary || found.withDictionary || preparing?.isActive == true) return
        if (System.currentTimeMillis() - failedAt < RETRY_AFTER_MS) return
        preparing = scope.launch {
            if (!japanese.prepare()) {
                failedAt = System.currentTimeMillis()
                return@launch
            }
            // The song may have changed while the dictionary came; the one shown now is written again.
            val shown = _state.value.songId ?: return@launch
            val latin = latinOf(cache.get(shown) ?: return@launch)
            _state.update { now -> if (now.songId == shown) now.copy(latin = latin) else now }
        }
    }

    /** How many places show the lyrics now; they are counted, as two can be on screen at once. */
    private val watchers = MutableStateFlow(0)

    init {
        scope.launch {
            val song = playback.state.map { it.song }.distinctUntilChanged { a, b -> a?.id == b?.id }
            combine(song, watchers) { s, count -> s to (count > 0) }.collect { (s, shown) ->
                if (shown && s?.id != _state.value.songId) load(s)
            }
        }
        scope.launch { latinOn.collect { if (it) prepareDictionary() } }
        scope.launch { wordsOn.drop(1).collect { if (it) lookAgain() } }
    }

    /** Forgets the lyrics found without looking for word times; those on screen are fetched again now, else once shown. */
    private fun lookAgain() {
        cache.evictAll()
        if (_state.value.lyrics?.hasWords == true) return
        when (watchers.value > 0) {
            true -> load(playback.state.value.song)
            false -> load(null)
        }
    }

    /**
     * Tells that a place showing the lyrics came on screen or went; they are only fetched while
     * at least one is. Every true needs its false.
     */
    fun setVisible(shown: Boolean) {
        watchers.update { count ->
            when (shown) {
                true -> count + 1
                false -> (count - 1).coerceAtLeast(0)
            }
        }
    }

    /** Tries again for the song playing now, after fetching failed. */
    fun retry() {
        val song = playback.state.value.song ?: return
        cache.remove(song.id)
        load(song)
    }

    /** Moves the synced lines of the song shown by [deltaMs], within [MAX_OFFSET_MS] either way. */
    fun shift(deltaMs: Long) = setOffset(_state.value.offsetMs + deltaMs)

    /** Puts the song's lines back at the times the lyrics came with. */
    fun resetOffset() = setOffset(0)

    private fun setOffset(offsetMs: Long) {
        val now = _state.value
        val id = now.songId ?: return
        val offset = offsetMs.coerceIn(-MAX_OFFSET_MS, MAX_OFFSET_MS)
        _state.value = now.copy(offsetMs = offset)
        // Only the last of a run of taps is written.
        saving?.cancel()
        saving = scope.launch {
            delay(SAVE_DELAY_MS)
            try {
                store.run { db ->
                    when (offset == 0L) {
                        true -> db.delete("lyrics_offsets", "song_id = ?", arrayOf(id))
                        false -> db.insertWithOnConflict(
                            "lyrics_offsets",
                            null,
                            ContentValues().apply {
                                put("song_id", id)
                                put("offset_ms", offset)
                            },
                            SQLiteDatabase.CONFLICT_REPLACE,
                        )
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "lyrics: cannot save the timing", e)
            }
        }
    }

    private suspend fun offsetOf(songId: String): Long = try {
        store.run { db ->
            db.rawQuery("SELECT offset_ms FROM lyrics_offsets WHERE song_id = ?", arrayOf(songId))
                .all { it.getLong(0) }.firstOrNull() ?: 0
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        0
    }

    private fun load(song: Song?) {
        job?.cancel()
        if (song == null) {
            _state.value = LyricsState()
            return
        }
        val cached = cache.get(song.id)
        _state.value = LyricsState(song.id, loading = true)
        job = scope.launch {
            // Read before any line shows, so a tap on the timing starts from the saved one.
            val offset = offsetOf(song.id)
            if (cached != null) {
                // Its Latin lines were worked out when it was first found.
                _state.value = LyricsState(song.id, cached.lyrics, offsetMs = offset, latin = latinOf(cached))
                prepareDictionary()
                return@launch
            }
            // Kept with a download: shown from the phone, with or without a network. Kept without
            // timing, or as having none, the providers are asked again, and the kept ones stand in
            // when they have nothing better or cannot be reached.
            val saved = savedOf(song.id)
            if (saved?.lyrics?.synced != null) {
                show(song.id, saved, offset)
                if (wordsOn.value && !saved.lyrics.hasWords) addWords(song, offset)
                return@launch
            }
            // Lines found first show while their words are looked for, but not at once: the words
            // mostly come within moments, and the lyrics would change right after they appear.
            var meanwhile: Job? = null
            try {
                val lyrics = source.lyrics(withLength(song)) { early ->
                    meanwhile = launch {
                        delay(WORDS_WAIT_MS)
                        val latin = latinOf(Found(early))
                        _state.value = LyricsState(song.id, early, offsetMs = offset, latin = latin)
                    }
                }
                meanwhile?.cancelAndJoin()
                val found = when (saved != null && lyrics?.synced == null && saved.lyrics != null) {
                    true -> saved
                    false -> Found(lyrics)
                }
                if (saved != null && found !== saved) write(song.id, lyrics)
                show(song.id, found, offset)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                meanwhile?.cancelAndJoin()
                if (saved != null) return@launch show(song.id, saved, offset)
                Log.w(TAG, "lyrics: cannot fetch lyrics", e)
                _state.value = LyricsState(song.id, failed = true, offsetMs = offset)
            }
        }
    }

    /**
     * Looks for the word times of a downloaded song whose lyrics were kept with only its lines
     * timed, and keeps and shows them when there are any by now. Offline it just leaves the lines.
     */
    private suspend fun addWords(song: Song, offset: Long) {
        try {
            val lyrics = source.lyrics(withLength(song))?.takeIf { it.hasWords } ?: return
            write(song.id, lyrics)
            show(song.id, Found(lyrics), offset)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.i(TAG, "lyrics: no word times for a kept song now")
        }
    }

    private suspend fun show(songId: String, found: Found, offset: Long) {
        val latin = latinOf(found)
        cache.put(songId, found)
        // Over lyrics already showing, the timing the user may have moved since stays.
        _state.update { now ->
            val moved = now.offsetMs.takeIf { now.songId == songId && now.lyrics != null }
            LyricsState(songId, found.lyrics, offsetMs = moved ?: offset, latin = latin)
        }
        prepareDictionary()
    }

    /**
     * Fetches and keeps the lyrics of [song] on the phone, for a download to show offline; a song
     * found to have none is kept as having none. Throws when the providers cannot be reached.
     */
    suspend fun keep(song: Song) {
        if (savedOf(song.id) != null) return
        write(song.id, source.lyrics(sized(song)))
    }

    /**
     * [song] with the length the player knows when it is the one playing. A song saved from a feed
     * may have none, and without it the timed lyrics from LRCLIB are not used.
     */
    private fun sized(song: Song): Song {
        if (song.durationMs > 0) return song
        val now = playback.state.value
        return when (now.songId == song.id && now.durationMs > 0) {
            true -> song.copy(durationMs = now.durationMs)
            false -> song
        }
    }

    private suspend fun write(songId: String, lyrics: Lyrics?) {
        store.run { db ->
            db.insertWithOnConflict(
                "saved_lyrics",
                null,
                ContentValues().apply {
                    put("song_id", songId)
                    put("synced", lyrics?.synced?.joinToString("\n") { "${it.timeMs}\t${it.text.replace('\n', ' ')}" })
                    put("words", WordTimes.write(lyrics?.synced))
                    put("plain", lyrics?.plain)
                    put("source", lyrics?.source)
                    put("saved_at", System.currentTimeMillis())
                },
                SQLiteDatabase.CONFLICT_REPLACE,
            )
        }
    }

    /** Lets go of the kept lyrics of the song [songId], once its download is removed. */
    suspend fun forget(songId: String) {
        store.run { db -> db.delete("saved_lyrics", "song_id = ?", arrayOf(songId)) }
    }

    /** Lets go of the kept lyrics of every song but [songIds], the ones still downloaded. */
    suspend fun forgetAllBut(songIds: Set<String>) {
        store.transaction { db ->
            val kept = db.rawQuery("SELECT song_id FROM saved_lyrics", null).all { it.getString(0) }
            kept.filterNot { it in songIds }.forEach { db.delete("saved_lyrics", "song_id = ?", arrayOf(it)) }
        }
    }

    /** The lyrics kept for [songId], none found included, or null when nothing is kept. */
    private suspend fun savedOf(songId: String): Found? = try {
        store.run { db ->
            db.rawQuery("SELECT synced, plain, source, words FROM saved_lyrics WHERE song_id = ?", arrayOf(songId)).all { row ->
                val synced = row.getString(0)?.lineSequence()?.mapNotNull { line ->
                    val tab = line.indexOf('\t')
                    if (tab < 0) return@mapNotNull null
                    line.substring(0, tab).toLongOrNull()?.let { LyricLine(it, line.substring(tab + 1)) }
                }?.toList()?.takeIf { it.isNotEmpty() }?.let { WordTimes.read(row.getString(3), it) }
                val plain = row.getString(1)
                Found(if (synced == null && plain == null) null else Lyrics(synced, plain, row.getString(2).orEmpty()))
            }.firstOrNull()
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        null
    }

    /**
     * [song] with its length. Songs from feeds often come without one, and synced lyrics are only
     * used when the length matches, so this waits a moment for the player to know it.
     */
    private suspend fun withLength(song: Song): Song {
        if (song.durationMs > 0) return song
        val known = withTimeoutOrNull(LENGTH_WAIT_MS) {
            playback.state.first { it.songId == song.id && it.durationMs > 0 }.durationMs
        } ?: return song
        return song.copy(durationMs = known)
    }

    companion object {
        /** How far the synced lines can be moved, earlier or later. */
        const val MAX_OFFSET_MS = 30_000L
        private const val LENGTH_WAIT_MS = 5_000L
        private const val WORDS_WAIT_MS = 800L
        private const val TAG = "Hihu"
        private const val MAX_CACHED = 50
        private const val SAVE_DELAY_MS = 1_000L
        private const val RETRY_AFTER_MS = 10 * 60_000L
    }
}
