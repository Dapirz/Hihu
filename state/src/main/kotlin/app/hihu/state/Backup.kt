package app.hihu.state

import android.Manifest
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.SystemClock
import android.provider.MediaStore
import android.util.JsonReader
import android.util.JsonToken
import android.util.JsonWriter
import android.util.Log
import android.util.MalformedJsonException
import app.hihu.music.CollectionKind
import app.hihu.music.Song
import app.hihu.music.SongLibrary
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.EOFException
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.io.PushbackReader
import java.time.LocalDate
import kotlin.math.abs

/** How much a backup holds. */
data class BackupCounts(val songs: Int, val favorites: Int, val playlists: Int)

/** What a backup file holds, shown before it is restored. [localSongs] of its songs are files on a phone. */
data class BackupPreview(val madeAt: Long, val counts: BackupCounts, val localSongs: Int)

/**
 * The weekly backup: whether it is [on], when the last one was saved on this phone (null before
 * the first), and whether the last try [failed].
 */
data class AutoBackup(val on: Boolean, val lastAt: Long?, val failed: Boolean)

/** Which piece of work [Backup] is busy with. */
enum class BackupTask { Saving, Reading, Restoring }

/** Why backing up or restoring stopped. */
enum class BackupFailure {
    /** The backup could not be written to Download/Hihu. */
    CannotWrite,

    /** The chosen file could not be opened or read to the end. */
    CannotRead,

    /** The file is not a Hihu backup, or a damaged one. */
    NotBackup,

    /** A newer Hihu made the file, in a form this one does not know. */
    Newer,

    /** The file is larger than any backup Hihu makes. */
    TooLarge,

    /** Restoring failed; nothing was changed. */
    CannotRestore,
}

/** Where backing up or restoring is. */
sealed interface BackupState {
    data object Idle : BackupState

    data class Working(val task: BackupTask) : BackupState

    /** Written; [path] says where the file is, like "Download/Hihu/hihu-backup-2026-12-27.json". */
    data class Saved(val counts: BackupCounts, val path: String) : BackupState

    /** A file is read and waits for [Backup.restore]. */
    data class Ready(val preview: BackupPreview) : BackupState

    /**
     * Restored, and Hihu has to start again. [leftOut] files on the phone were not found here;
     * [settingsSaved] is false when everything came back but the settings.
     */
    data class Restored(val counts: BackupCounts, val leftOut: Int, val settingsSaved: Boolean) : BackupState

    data class Failed(val reason: BackupFailure) : BackupState
}

/**
 * Writes what Hihu keeps for the user into one JSON file in Download/Hihu, and reads one back, as
 * Android's own backup leaves the database out. Downloads, the queue, saved lyrics and the account
 * are not in it. Restoring only adds: nothing in Hihu is deleted, but settings take the file's
 * values. The other state holders keep their old lists afterwards, so Hihu must [restart].
 * With [setAutomatic] on, a backup is also saved once a week without being asked, see [saveIfDue].
 */
class Backup(
    context: Context,
    private val store: Store,
    private val preferences: Preferences,
    private val library: SongLibrary,
    private val version: String,
    private val scope: CoroutineScope,
    /** Ends this process and opens Hihu again. */
    restart: () -> Unit,
) {
    private val context = context.applicationContext
    private val relaunch = restart

    private val _state = MutableStateFlow<BackupState>(BackupState.Idle)
    val state: StateFlow<BackupState> = _state.asStateFlow()

    private var job: Job? = null

    /** The file read by [read], until it is restored or let go. */
    private var pending: BackupData? = null

    private val _automatic = MutableStateFlow(
        AutoBackup(preferences.autoBackup.value, preferences.autoBackupAt.takeIf { it > 0 }, failed = false),
    )
    val automatic: StateFlow<AutoBackup> = _automatic.asStateFlow()

    /** The automatic backup's own, so it shows no dialog and leaves a restore on screen alone. */
    private var autoJob: Job? = null

    /** When the automatic backup last failed, on the clock that only runs forward; null after one that worked. */
    private var autoFailedAt: Long? = null

    /** The permission [restore] needs to find the files on the phone again. */
    val audioPermission: String = when (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        true -> Manifest.permission.READ_MEDIA_AUDIO
        false -> Manifest.permission.READ_EXTERNAL_STORAGE
    }

    /** Writes a backup into the phone's shared Download/Hihu folder, as a new file each time. */
    fun save() {
        if (busy()) return
        start(BackupTask.Saving)
        job = scope.launch {
            _state.value = try {
                val data = gather()
                val path = withContext(Dispatchers.IO) { writeToDownloads(data, MANUAL_NAME) }
                BackupState.Saved(data.counts(), path)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // The kind of error only: its message can hold the file's address.
                Log.w(TAG, "backup: cannot write the file (${e.javaClass.simpleName})")
                BackupState.Failed(BackupFailure.CannotWrite)
            }
        }
    }

    /** Turns the weekly backup on, saving one right away if it is due, or off, stopping one under way. */
    fun setAutomatic(on: Boolean) {
        preferences.setAutoBackup(on)
        _automatic.update { it.copy(on = on) }
        when (on) {
            true -> saveWhenDue(waitMs = 0)
            false -> autoJob?.cancel()
        }
    }

    /**
     * The backup made by itself, to call whenever Hihu comes on screen. It saves at most once in
     * 7 days, not again within an hour of a failure, and never with the choice off. It waits a
     * little first, so as not to hold up the database while the app opens.
     */
    fun saveIfDue() = saveWhenDue(START_DELAY_MS)

    private fun saveWhenDue(waitMs: Long) {
        if (!preferences.autoBackup.value || autoJob?.isActive == true || restoring()) return
        // A time in the future means the clock was set back, which must not hold the backup off.
        if (System.currentTimeMillis() - preferences.autoBackupAt in 0 until WEEK_MS) return
        autoFailedAt?.let { if (SystemClock.elapsedRealtime() - it < RETRY_MS) return }
        autoJob = scope.launch {
            delay(waitMs)
            if (!preferences.autoBackup.value || restoring()) return@launch
            try {
                val data = gather()
                withContext(Dispatchers.IO) {
                    writeToDownloads(data, AUTO_NAME)
                    val now = System.currentTimeMillis()
                    preferences.autoBackupAt = now
                    autoFailedAt = null
                    _automatic.update { it.copy(lastAt = now, failed = false) }
                    pruneAutomatic()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "backup: cannot save the automatic backup (${e.javaClass.simpleName})")
                autoFailedAt = SystemClock.elapsedRealtime()
                _automatic.update { it.copy(failed = true) }
            }
        }
    }

    /**
     * Deletes all but the [AUTO_KEPT] newest automatic backups in Download/Hihu. Backups made by
     * hand are never touched. A failure here only leaves old files behind.
     */
    private fun pruneAutomatic() {
        try {
            val resolver = context.contentResolver
            val collection = MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            val found = resolver.query(
                collection,
                arrayOf(MediaStore.MediaColumns._ID),
                "${MediaStore.MediaColumns.RELATIVE_PATH} = ? AND ${MediaStore.MediaColumns.DISPLAY_NAME} LIKE ? " +
                    "AND ${MediaStore.MediaColumns.IS_PENDING} = 0",
                // Android keeps the path with a slash at its end.
                arrayOf("$FOLDER_PATH/", "$AUTO_NAME-%.json"),
                "${MediaStore.MediaColumns._ID} DESC",
            )?.all { it.getLong(0) }.orEmpty()
            for (id in found.drop(AUTO_KEPT)) {
                // One made by an earlier install is not Hihu's to delete any more.
                runCatching { resolver.delete(ContentUris.withAppendedId(collection, id), null, null) }
                    .onFailure { Log.w(TAG, "backup: cannot delete an old backup (${it.javaClass.simpleName})") }
            }
        } catch (e: Exception) {
            Log.w(TAG, "backup: cannot delete old backups (${e.javaClass.simpleName})")
        }
    }

    /** Reads and checks the whole file at [uri] without changing anything, then offers it as [BackupState.Ready]. */
    fun read(uri: Uri) {
        if (busy()) return
        start(BackupTask.Reading)
        job = scope.launch {
            _state.value = try {
                val data = withContext(Dispatchers.IO) { parse(uri) }
                pending = data
                BackupState.Ready(BackupPreview(data.madeAt, data.counts(), data.songs.count { it.isFile() }))
            } catch (e: CancellationException) {
                throw e
            } catch (e: BackupRefused) {
                failedToRead(e, e.reason)
            } catch (e: MalformedJsonException) {
                failedToRead(e, BackupFailure.NotBackup)
            } catch (e: EOFException) {
                failedToRead(e, BackupFailure.NotBackup)
            } catch (e: IOException) {
                failedToRead(e, BackupFailure.CannotRead)
            } catch (e: SecurityException) {
                failedToRead(e, BackupFailure.CannotRead)
            } catch (e: Exception) {
                failedToRead(e, BackupFailure.NotBackup)
            } catch (e: OutOfMemoryError) {
                failedToRead(e, BackupFailure.TooLarge)
            }
        }
    }

    /**
     * Merges the file read by [read] into Hihu. Files on the phone are looked up again, which
     * takes [audioPermission]; without it they are left out.
     */
    fun restore() {
        val data = pending ?: return
        if (_state.value !is BackupState.Ready) return
        start(BackupTask.Restoring)
        job = scope.launch {
            _state.value = try {
                val songs = withContext(Dispatchers.IO) { onThisPhone(data.songs) }
                val playlists = store.transaction { db -> db.merge(data, songs) }
                // Only now that everything else is in. The ids of playlists differ from the file's.
                val kept = data.kept.mapNotNullTo(HashSet()) { playlists[it] }
                val saved = withContext(Dispatchers.IO) { preferences.restore(data.settings, kept) }
                if (!saved) Log.w(TAG, "backup: cannot save the restored settings")
                BackupState.Restored(
                    counts = BackupCounts(songs.size, data.favorites.count { it.key in songs }, data.playlists.size),
                    leftOut = data.songs.size - songs.size,
                    settingsSaved = saved,
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "backup: cannot restore (${e.javaClass.simpleName})")
                BackupState.Failed(BackupFailure.CannotRestore)
            }
        }
    }

    /**
     * Forgets a finished or failed piece of work, or stops reading a file. Does nothing while
     * writing, and after a restore, which only [restart] ends.
     */
    fun reset() {
        val now = _state.value
        if (now is BackupState.Restored || now is BackupState.Working && now.task != BackupTask.Reading) return
        job?.cancel()
        job = null
        pending = null
        _state.value = BackupState.Idle
    }

    /** Starts Hihu again, so everything shows what a restore brought back. */
    fun restart() = relaunch()

    private fun busy(): Boolean = _state.value.let { it is BackupState.Working || it is BackupState.Restored }

    private fun restoring(): Boolean = _state.value.let {
        it is BackupState.Restored || it is BackupState.Working && it.task == BackupTask.Restoring
    }

    /** Shows [task] as running, and lets go of a file read before unless it is the one being restored. */
    private fun start(task: BackupTask) {
        job?.cancel()
        if (task != BackupTask.Restoring) pending = null
        _state.value = BackupState.Working(task)
    }

    private fun failedToRead(cause: Throwable, reason: BackupFailure): BackupState {
        Log.w(TAG, "backup: cannot read the file (${cause.javaClass.simpleName})")
        return BackupState.Failed(reason)
    }

    /** Everything a backup holds, read in one transaction so the tables agree with each other. */
    private suspend fun gather(): BackupData {
        val settings = preferences.exported()
        val kept = preferences.keptPlaylists.value
        return store.transaction { db ->
            fun keyed(sql: String) = db.rawQuery(sql, null).all { Keyed(it.getString(0), it.getLong(1)) }
            val members = db.rawQuery("SELECT playlist_id, song_id FROM playlist_songs ORDER BY playlist_id, position", null)
                .all { it.getLong(0) to it.getString(1) }
                .groupBy({ it.first }, { it.second })
            val playlists = db.rawQuery("SELECT id, name, created_at FROM playlists ORDER BY created_at", null)
                .all { SavedPlaylist(it.getLong(0), it.getString(1), it.getLong(2), members[it.getLong(0)].orEmpty()) }
            val ids = playlists.mapTo(HashSet()) { it.id }
            val favorites = keyed("SELECT song_id, added_at FROM favorites")
            val history = keyed("SELECT song_id, played_at FROM history ORDER BY played_at")
            val listening = db.rawQuery("SELECT day, song_id, ms FROM listening", null)
                .all { Heard(it.getLong(0), it.getString(1), it.getLong(2)) }
            val hidden = keyed("SELECT song_id, hidden_at FROM hidden_songs")
            val offsets = keyed("SELECT song_id, offset_ms FROM lyrics_offsets")
            val resumes = db.rawQuery("SELECT song_id, position_ms, saved_at FROM resume_positions", null)
                .all { Resume(it.getString(0), it.getLong(1), it.getLong(2)) }
            val sources = db.rawQuery("SELECT kind, ref, title, subtitle, artwork, played_at FROM recent_sources", null)
                .all { Source(it.getString(0), it.getString(1), it.getString(2), it.getString(3), it.getString(4), it.getLong(5)) }
                .filter { it.kind != LOCAL_SOURCE || it.ref.toLongOrNull() in ids }

            val pointedAt = HashSet<String>()
            listOf(favorites, history, hidden, offsets).forEach { rows -> rows.mapTo(pointedAt) { it.key } }
            members.values.forEach(pointedAt::addAll)
            listening.mapTo(pointedAt) { it.song }
            resumes.mapTo(pointedAt) { it.song }
            val songs = db.rawQuery("SELECT $SONG_COLUMNS FROM songs s", null).all { it.readSong() }
                .filter { it.id in pointedAt }

            BackupData(
                madeAt = System.currentTimeMillis(),
                songs = songs,
                favorites = favorites,
                playlists = playlists,
                history = history,
                listening = listening,
                hiddenSongs = hidden,
                hiddenArtists = keyed("SELECT name, hidden_at FROM hidden_artists"),
                offsets = offsets,
                resumes = resumes,
                sources = sources,
                searches = keyed("SELECT query, searched_at FROM search_history"),
                settings = settings,
                kept = kept.filterTo(HashSet()) { it in ids },
            )
        }
    }

    /**
     * Writes [data] as a new file in Download/Hihu, named [nameStart] and the date, and returns where
     * it is, under the name Android gave it: a name already taken gets a number, so an earlier backup
     * stays. The file stays hidden from other apps until it is whole, and is deleted if it fails.
     */
    private fun CoroutineScope.writeToDownloads(data: BackupData, nameStart: String): String {
        val resolver = context.contentResolver
        val name = "$nameStart-${LocalDate.now()}.json"
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, "application/json")
            put(MediaStore.MediaColumns.RELATIVE_PATH, FOLDER_PATH)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val collection = MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val uri = resolver.insert(collection, values) ?: throw IOException("backup: no file")
        try {
            val output = resolver.openOutputStream(uri, "wt") ?: throw IOException("backup: no stream")
            // Closing the writer writes what is still buffered, so a full disk fails here too.
            output.use { JsonWriter(it.writer(Charsets.UTF_8).buffered()).use { json -> json.write(data) } }
            ensureActive()
            val done = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
            if (resolver.update(uri, done, null, null) == 0) throw IOException("backup: file not published")
        } catch (e: Throwable) {
            runCatching { resolver.delete(uri, null, null) }
            throw e
        }
        // The backup is saved by now, so a name that cannot be read back is no failure.
        val saved = runCatching {
            resolver.query(uri, arrayOf(MediaStore.MediaColumns.DISPLAY_NAME), null, null, null)
                ?.use { if (it.moveToFirst()) it.getString(0) else null }
        }.getOrNull()
        return "$FOLDER_PATH/${saved ?: name}"
    }

    private fun JsonWriter.write(data: BackupData) {
        beginObject()
        // First, so a newer form is told apart before anything else of it is read.
        name("hihu_backup").value(FORMAT.toLong())
        name("app").value(version)
        name("made_at").value(data.madeAt)
        list("songs", data.songs) {
            name("id").value(it.id)
            name("title").value(it.title)
            name("artist").value(it.artist)
            name("album").value(it.album)
            name("duration_ms").value(it.durationMs)
            name("uri").value(it.uri)
            name("artwork").value(it.artworkUri)
        }
        keyed("favorites", data.favorites, "song", "added_at")
        list("playlists", data.playlists) { playlist ->
            name("id").value(playlist.id)
            name("name").value(playlist.name)
            name("created_at").value(playlist.createdAt)
            name("songs").beginArray()
            playlist.songs.forEach { value(it) }
            endArray()
        }
        keyed("history", data.history, "song", "played_at")
        list("listening", data.listening) {
            name("day").value(it.day)
            name("song").value(it.song)
            name("ms").value(it.ms)
        }
        keyed("hidden_songs", data.hiddenSongs, "song", "hidden_at")
        keyed("hidden_artists", data.hiddenArtists, "name", "hidden_at")
        keyed("lyrics_offsets", data.offsets, "song", "offset_ms")
        list("resume_positions", data.resumes) {
            name("song").value(it.song)
            name("position_ms").value(it.positionMs)
            name("saved_at").value(it.savedAt)
        }
        list("recent_sources", data.sources) {
            name("kind").value(it.kind)
            name("ref").value(it.ref)
            name("title").value(it.title)
            name("subtitle").value(it.subtitle)
            name("artwork").value(it.artwork)
            name("played_at").value(it.playedAt)
        }
        keyed("search_history", data.searches, "query", "searched_at")
        name("settings").beginObject()
        data.settings.forEach { (key, value) -> setting(key, value) }
        endObject()
        name("kept_playlists").beginArray()
        data.kept.forEach { value(it) }
        endArray()
        endObject()
    }

    private fun <T> JsonWriter.list(name: String, rows: List<T>, fields: JsonWriter.(T) -> Unit) {
        name(name).beginArray()
        rows.forEach {
            beginObject()
            fields(it)
            endObject()
        }
        endArray()
    }

    private fun JsonWriter.keyed(name: String, rows: List<Keyed>, key: String, value: String) = list(name, rows) {
        name(key).value(it.key)
        name(value).value(it.value)
    }

    /** One setting with its type, since JSON alone does not tell a whole number from a decimal one. */
    private fun JsonWriter.setting(key: String, value: Any) {
        val type = when (value) {
            is Boolean -> "boolean"
            is Int -> "int"
            is Float -> "float"
            is String -> "string"
            else -> return
        }
        name(key).beginObject()
        name("type").value(type)
        name("value")
        when (value) {
            is Boolean -> value(value)
            is Int -> value(value.toLong())
            is Float -> value(value.toDouble())
            is String -> value(value)
        }
        endObject()
    }

    private fun parse(uri: Uri): BackupData {
        val input = context.contentResolver.openInputStream(uri) ?: throw IOException("backup: no stream")
        return input.use { stream ->
            val text = PushbackReader(CappedInput(stream).reader(Charsets.UTF_8).buffered())
            // An editor on a computer may have put a byte order mark in front.
            val first = text.read()
            if (first != -1 && first != BYTE_ORDER_MARK) text.unread(first)
            BackupParser(JsonReader(text)).parse()
        }
    }

    /**
     * The songs of a file as they are on this phone, by their id in the file. A file on the phone
     * may have another id now, so it is found by its tags; one not found is not in the result.
     */
    private suspend fun onThisPhone(songs: List<Song>): Map<String, Song> {
        val allowed = context.checkSelfPermission(audioPermission) == PackageManager.PERMISSION_GRANTED
        val device = when (allowed && songs.any { it.isFile() }) {
            true -> library.songs()
            false -> emptyList()
        }
        val byUri = device.associateBy { it.uri }
        val byTags = device.groupBy { it.title to it.artist }
        fun near(a: Song, b: Song) = abs(a.durationMs - b.durationMs) <= LENGTH_SLACK_MS
        val found = LinkedHashMap<String, Song>()
        for (song in songs) {
            val here = when (song.isFile()) {
                true -> byUri[song.uri]?.takeIf { it.title == song.title && near(it, song) }
                    ?: byTags[song.title to song.artist].orEmpty().filter { near(it, song) }
                        .minWithOrNull(compareBy<Song>({ it.album != song.album }, { abs(it.durationMs - song.durationMs) }))
                false -> song
            }
            if (here != null) found[song.id] = here
        }
        return found
    }

    /**
     * Adds [data] to what is in the database, keeping what is there, and returns the id each
     * playlist of the file has here. [songs] maps a song id in the file to the song to use.
     */
    private fun SQLiteDatabase.merge(data: BackupData, songs: Map<String, Song>): Map<Long, Long> {
        // Never replaced: a song already known stays as it is.
        songs.values.forEach { song ->
            add("songs") {
                put("id", song.id)
                put("title", song.title)
                put("artist", song.artist)
                put("album", song.album)
                put("duration_ms", song.durationMs)
                put("uri", song.uri)
                put("artwork_uri", song.artworkUri)
            }
        }
        for (row in data.favorites) {
            val id = songs[row.key]?.id ?: continue
            add("favorites") {
                put("song_id", id)
                put("added_at", row.value)
            }
        }
        val playlists = HashMap<Long, Long>()
        for (playlist in data.playlists) {
            val id = rawQuery(
                "SELECT id FROM playlists WHERE name = ? AND created_at = ? ORDER BY id LIMIT 1",
                arrayOf(playlist.name, playlist.createdAt.toString()),
            ).all { it.getLong(0) }.firstOrNull() ?: insertOrThrow(
                "playlists",
                null,
                ContentValues().apply {
                    put("name", playlist.name)
                    put("created_at", playlist.createdAt)
                },
            )
            playlists[playlist.id] = id
            var next = rawQuery("SELECT COALESCE(MAX(position) + 1, 0) FROM playlist_songs WHERE playlist_id = ?", arrayOf(id.toString()))
                .all { it.getInt(0) }.first()
            for (old in playlist.songs) {
                val song = songs[old]?.id ?: continue
                val added = add("playlist_songs") {
                    put("playlist_id", id)
                    put("song_id", song)
                    put("position", next)
                }
                if (added) next++
            }
        }
        for (row in data.history) {
            val id = songs[row.key]?.id ?: continue
            val there = rawQuery("SELECT 1 FROM history WHERE played_at = ? AND song_id = ? LIMIT 1", arrayOf(row.value.toString(), id))
                .use { it.moveToFirst() }
            if (!there) add("history") {
                put("song_id", id)
                put("played_at", row.value)
            }
        }
        // Two songs of the file can be one here, like a file once kept twice: their times add up.
        val heard = HashMap<Pair<Long, String>, Long>()
        for (row in data.listening) {
            val id = songs[row.song]?.id ?: continue
            heard.merge(row.day to id, row.ms, Long::plus)
        }
        for ((key, ms) in heard) {
            val (day, id) = key
            // The larger of this and what is here, never the sum, so restoring again adds nothing.
            execSQL("INSERT OR IGNORE INTO listening (day, song_id, ms) VALUES (?, ?, ?)", arrayOf<Any>(day, id, ms))
            execSQL("UPDATE listening SET ms = MAX(ms, ?) WHERE day = ? AND song_id = ?", arrayOf<Any>(ms, day, id))
        }
        for (row in data.hiddenSongs) {
            val id = songs[row.key]?.id ?: continue
            add("hidden_songs") {
                put("song_id", id)
                put("hidden_at", row.value)
            }
        }
        data.hiddenArtists.forEach { row ->
            add("hidden_artists") {
                put("name", row.key)
                put("hidden_at", row.value)
            }
        }
        for (row in data.offsets) {
            val id = songs[row.key]?.id ?: continue
            add("lyrics_offsets") {
                put("song_id", id)
                put("offset_ms", row.value)
            }
        }
        for (row in data.resumes) {
            val id = songs[row.song]?.id ?: continue
            add("resume_positions") {
                put("song_id", id)
                put("position_ms", row.positionMs)
                put("saved_at", row.savedAt)
            }
        }
        for (source in data.sources) {
            // A local playlist is pointed at by its id here; keys are made as RecentSources makes them.
            val local = source.kind == LOCAL_SOURCE
            val ref = when (local) {
                true -> source.ref.toLongOrNull()?.let { playlists[it] }?.toString() ?: continue
                false -> source.ref
            }
            add("recent_sources") {
                put("key", when (local) { true -> "$LOCAL_SOURCE:$ref"; false -> "yt:$ref" })
                put("kind", source.kind)
                put("ref", ref)
                put("title", source.title)
                put("subtitle", source.subtitle)
                put("artwork", source.artwork)
                put("played_at", source.playedAt)
            }
        }
        data.searches.forEach { row ->
            add("search_history") {
                put("query", row.key)
                put("searched_at", row.value)
            }
        }
        return playlists
    }

    /** Inserts one row unless one like it is there already; true when it was added. */
    private fun SQLiteDatabase.add(table: String, fill: ContentValues.() -> Unit): Boolean =
        insertWithOnConflict(table, null, ContentValues().apply(fill), SQLiteDatabase.CONFLICT_IGNORE) != -1L

    private companion object {
        const val TAG = "Hihu"

        /** The folder in the phone's Download folder that backups are saved in. */
        const val FOLDER = "Hihu"
        val FOLDER_PATH = "${Environment.DIRECTORY_DOWNLOADS}/$FOLDER"

        /** How the names of backups made by hand and by itself start; only the latter are pruned. */
        const val MANUAL_NAME = "hihu-backup"
        const val AUTO_NAME = "hihu-auto"

        /** How many automatic backups stay in the folder. */
        const val AUTO_KEPT = 4
        const val WEEK_MS = 7 * 24 * 60 * 60 * 1000L
        const val RETRY_MS = 60 * 60 * 1000L

        /** How long after Hihu comes on screen the automatic backup starts. */
        const val START_DELAY_MS = 5_000L

        /** How far apart two lengths of the same file may be read. */
        const val LENGTH_SLACK_MS = 2_000L
        const val BYTE_ORDER_MARK = 0xFEFF
    }
}

/** The form of the file; goes up only when an older Hihu could not read it rightly. */
private const val FORMAT = 1

/** As `RecentSources` marks a playlist of Hihu's own. */
private const val LOCAL_SOURCE = "Local"

/** A row that is a text, such as a song id or a search, and one number. */
private class Keyed(val key: String, val value: Long)

private class SavedPlaylist(val id: Long, val name: String, val createdAt: Long, val songs: List<String>)

private class Heard(val day: Long, val song: String, val ms: Long)

private class Resume(val song: String, val positionMs: Long, val savedAt: Long)

private class Source(val kind: String, val ref: String, val title: String?, val subtitle: String?, val artwork: String?, val playedAt: Long)

/** The contents of one backup file; song ids are the ones on the phone that made it. */
private class BackupData(
    val madeAt: Long,
    val songs: List<Song>,
    val favorites: List<Keyed>,
    val playlists: List<SavedPlaylist>,
    val history: List<Keyed>,
    val listening: List<Heard>,
    val hiddenSongs: List<Keyed>,
    val hiddenArtists: List<Keyed>,
    val offsets: List<Keyed>,
    val resumes: List<Resume>,
    val sources: List<Source>,
    val searches: List<Keyed>,
    val settings: Map<String, Any>,
    val kept: Set<Long>,
) {
    fun counts() = BackupCounts(songs.size, favorites.size, playlists.size)
}

/** A file read well enough to know why it cannot be used. */
private class BackupRefused(val reason: BackupFailure) : RuntimeException()

/** Whether the song is a file on a phone rather than one from YouTube Music. */
private fun Song.isFile(): Boolean = uri.startsWith("content://")

/** Stops reading a file far larger than any backup, before it fills the memory. */
private class CappedInput(input: InputStream) : FilterInputStream(input) {
    private var left = 64L * 1024 * 1024

    override fun read(): Int = super.read().also { if (it >= 0) take(1) }

    override fun read(b: ByteArray, off: Int, len: Int): Int = super.read(b, off, len).also { if (it > 0) take(it) }

    private fun take(count: Int) {
        left -= count
        if (left < 0) throw BackupRefused(BackupFailure.TooLarge)
    }
}

/**
 * Reads a backup from [json], trusting nothing in it: unknown keys are skipped, a row that makes
 * no sense is dropped, and so is one pointing at a song the file does not have. Throws when the
 * file as a whole is not a backup.
 */
private class BackupParser(private val json: JsonReader) {
    private var entries = 0

    fun parse(): BackupData {
        var format: Int? = null
        var madeAt = 0L
        var songs = emptyList<Song>()
        var favorites = emptyList<Keyed>()
        var playlists = emptyList<SavedPlaylist>()
        var history = emptyList<Keyed>()
        var listening = emptyList<Heard>()
        var hiddenSongs = emptyList<Keyed>()
        var hiddenArtists = emptyList<Keyed>()
        var offsets = emptyList<Keyed>()
        var resumes = emptyList<Resume>()
        var sources = emptyList<Source>()
        var searches = emptyList<Keyed>()
        var settings = emptyMap<String, Any>()
        var kept = emptyList<Long>()

        json.beginObject()
        while (json.hasNext()) {
            when (json.nextName()) {
                "hihu_backup" -> format = json.nextInt().also {
                    if (it > FORMAT) throw BackupRefused(BackupFailure.Newer)
                    if (it < 1) throw BackupRefused(BackupFailure.NotBackup)
                }
                "made_at" -> madeAt = json.nextLong().coerceIn(0, LATEST_MS)
                "songs" -> songs = rows("id", "title", "artist", "album", "duration_ms", "uri", "artwork", read = ::song)
                "favorites" -> favorites = keyed("song", "added_at")
                "playlists" -> playlists = rows("id", "name", "created_at", "songs", read = ::playlist)
                "history" -> history = keyed("song", "played_at")
                "listening" -> listening = rows("day", "song", "ms", read = ::heard)
                "hidden_songs" -> hiddenSongs = keyed("song", "hidden_at")
                "hidden_artists" -> hiddenArtists = keyed("name", "hidden_at")
                "lyrics_offsets" -> offsets = keyed("song", "offset_ms")
                "resume_positions" -> resumes = rows("song", "position_ms", "saved_at", read = ::resume)
                "recent_sources" -> sources = rows("kind", "ref", "title", "subtitle", "artwork", "played_at", read = ::source)
                "search_history" -> searches = keyed("query", "searched_at")
                "settings" -> settings = settings()
                "kept_playlists" -> kept = strings().mapNotNull(String::toLongOrNull)
                else -> json.skipValue()
            }
        }
        json.endObject()
        if (format == null) throw BackupRefused(BackupFailure.NotBackup)

        val known = songs.distinctBy { it.id }
        val ids = known.mapTo(HashSet()) { it.id }
        val playlistIds = playlists.mapTo(HashSet()) { it.id }
        // Newest-first lists drop their oldest rows; one dated years ahead would never leave.
        val latest = System.currentTimeMillis() + DAY_MS
        return BackupData(
            madeAt = madeAt,
            songs = known,
            favorites = favorites.filter { it.key in ids },
            playlists = playlists.map { SavedPlaylist(it.id, it.name, it.createdAt, it.songs.filter(ids::contains)) },
            history = history.filter { it.key in ids && it.value <= latest },
            listening = listening.filter { it.song in ids },
            hiddenSongs = hiddenSongs.filter { it.key in ids },
            hiddenArtists = hiddenArtists,
            offsets = offsets.filter { it.key in ids && it.value in -SongLyrics.MAX_OFFSET_MS..SongLyrics.MAX_OFFSET_MS },
            resumes = resumes.filter { it.song in ids },
            sources = sources.filter { it.playedAt <= latest && (it.kind != LOCAL_SOURCE || it.ref.toLongOrNull() in playlistIds) },
            searches = searches.filter { it.value <= latest },
            settings = settings,
            kept = kept.filterTo(HashSet()) { it in playlistIds },
        )
    }

    private fun count() {
        if (++entries > MAX_ENTRIES) throw BackupRefused(BackupFailure.TooLarge)
    }

    /** The [wanted] fields of the next object: texts and numbers as text, booleans, and lists of texts. */
    private fun row(wanted: Array<out String>): Map<String, Any?> {
        count()
        val fields = HashMap<String, Any?>()
        json.beginObject()
        while (json.hasNext()) {
            val name = json.nextName()
            if (name !in wanted) {
                json.skipValue()
                continue
            }
            fields[name] = when (json.peek()) {
                JsonToken.STRING, JsonToken.NUMBER -> json.nextString()
                JsonToken.BOOLEAN -> json.nextBoolean()
                JsonToken.BEGIN_ARRAY -> strings()
                else -> {
                    json.skipValue()
                    null
                }
            }
        }
        json.endObject()
        return fields
    }

    private fun <T : Any> rows(vararg wanted: String, read: (Map<String, Any?>) -> T?): List<T> {
        val rows = ArrayList<T>()
        json.beginArray()
        while (json.hasNext()) read(row(wanted))?.let(rows::add)
        json.endArray()
        return rows
    }

    private fun strings(): List<String> {
        val strings = ArrayList<String>()
        json.beginArray()
        while (json.hasNext()) {
            count()
            when (json.peek()) {
                JsonToken.STRING, JsonToken.NUMBER -> strings.add(json.nextString())
                else -> json.skipValue()
            }
        }
        json.endArray()
        return strings
    }

    private fun keyed(key: String, value: String): List<Keyed> = rows(key, value) { row ->
        val text = row.text(key)?.takeIf { it.isNotEmpty() }
        val number = row.number(value)
        when (text == null || number == null) {
            true -> null
            false -> Keyed(text, number)
        }
    }

    /** A song, only with an address Hihu itself would have given it, and the id that goes with it. */
    private fun song(row: Map<String, Any?>): Song? {
        val id = row["id"] as? String ?: return null
        val uri = row["uri"] as? String ?: return null
        val expected = YOUTUBE_URI.matchEntire(uri)?.let { "yt:" + it.groupValues[1] }
            ?: FILE_URI.matchEntire(uri)?.let { "local:" + it.groupValues[1] }
        if (id != expected) return null
        return Song(
            id = id,
            title = row.text("title") ?: return null,
            artist = row.text("artist"),
            album = row.text("album"),
            durationMs = row.number("duration_ms")?.coerceIn(0, LATEST_MS) ?: 0,
            uri = uri,
            artworkUri = picture(row["artwork"]),
        )
    }

    private fun playlist(row: Map<String, Any?>): SavedPlaylist? {
        val id = row.number("id") ?: return null
        val name = row.text("name") ?: return null
        val createdAt = row.number("created_at") ?: return null
        val songs = (row["songs"] as? List<*>).orEmpty().filterIsInstance<String>()
        return SavedPlaylist(id, name, createdAt, songs)
    }

    private fun heard(row: Map<String, Any?>): Heard? {
        val day = row.number("day")?.takeIf { it in 0..LAST_DAY } ?: return null
        val song = row.text("song") ?: return null
        val ms = row.number("ms") ?: return null
        return Heard(day, song, ms.coerceIn(0, MOST_MS_A_DAY))
    }

    private fun resume(row: Map<String, Any?>): Resume? {
        val song = row.text("song") ?: return null
        val position = row.number("position_ms")?.takeIf { it in 0..LATEST_MS } ?: return null
        return Resume(song, position, row.number("saved_at") ?: 0)
    }

    private fun source(row: Map<String, Any?>): Source? {
        val kind = row.text("kind")?.takeIf { kind -> kind == LOCAL_SOURCE || CollectionKind.entries.any { it.name == kind } }
            ?: return null
        val ref = row.text("ref")?.takeIf { it.isNotBlank() } ?: return null
        return Source(kind, ref, row.text("title"), row.text("subtitle"), picture(row["artwork"]), row.number("played_at") ?: 0)
    }

    private fun settings(): Map<String, Any> {
        val settings = HashMap<String, Any>()
        json.beginObject()
        while (json.hasNext()) {
            val key = json.nextName()
            if (key.length > MAX_KEY || json.peek() != JsonToken.BEGIN_OBJECT) {
                json.skipValue()
                continue
            }
            val row = row(arrayOf("type", "value"))
            val raw = row["value"]
            val value: Any? = when (row["type"]) {
                "boolean" -> raw as? Boolean
                "int" -> (raw as? String)?.toIntOrNull()
                "float" -> (raw as? String)?.toFloatOrNull()?.takeIf { it.isFinite() }
                "string" -> (raw as? String)?.takeIf { it.length <= MAX_KEY }
                else -> null
            }
            // A list's order is always a text; any other type would stop Hihu from starting.
            if (value != null && (!key.startsWith("sort_") || value is String)) settings[key] = value
        }
        json.endObject()
        return settings
    }

    private fun Map<String, Any?>.text(name: String): String? = (this[name] as? String)?.take(MAX_TEXT)

    private fun Map<String, Any?>.number(name: String): Long? = (this[name] as? String)?.toLongOrNull()

    /** A cover's address, only one that loads from the web or from the phone's own media. */
    private fun picture(value: Any?): String? = (value as? String)?.takeIf { address ->
        address.length <= MAX_ADDRESS && PICTURE_PREFIXES.any { address.startsWith(it) }
    }

    private companion object {
        val YOUTUBE_URI = Regex("""hihu-yt://([A-Za-z0-9_-]{5,32})(?:\?live=1)?""")
        val FILE_URI = Regex("""content://media/[A-Za-z0-9_-]+/audio/media/([0-9]{1,19})""")
        val PICTURE_PREFIXES = listOf("https://", "http://", "content://")
        /** Longer than any title or name; a name cut here would no longer match the one it came from. */
        const val MAX_TEXT = 10_000
        const val DAY_MS = 24 * 60 * 60 * 1000L
        const val MAX_ADDRESS = 4_000
        const val MAX_KEY = 200
        const val MAX_ENTRIES = 600_000

        /** Far past any time or length Hihu writes, in milliseconds. */
        const val LATEST_MS = 10_000_000_000_000L
        const val LAST_DAY = 1_000_000L
        const val MOST_MS_A_DAY = 2 * 24 * 60 * 60 * 1000L
    }
}
