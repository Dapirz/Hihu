package app.hihu.state

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import app.hihu.music.Song

/** The queue as it was last saved: its songs, which one was playing, how far in, and how it plays. */
data class QueueSnapshot(
    val songs: List<Song>,
    val index: Int,
    val positionMs: Long,
    val shuffle: Boolean = false,
    val repeat: Repeat = Repeat.Off,
)

/** Saves the play queue to the database so it is still there after the app is closed. */
class SavedQueue(private val store: Store) {

    suspend fun save(snapshot: QueueSnapshot) = store.transaction { db ->
        db.delete("queue", null, null)
        snapshot.songs.forEachIndexed { position, song ->
            db.putSong(song)
            db.insert("queue", null, ContentValues().apply {
                put("position", position)
                put("song_id", song.id)
            })
        }
        db.putState(KEY_INDEX, snapshot.index.toLong())
        db.putState(KEY_POSITION, snapshot.positionMs)
        db.putModes(snapshot.shuffle, snapshot.repeat)
    }

    /** Updates only the shuffle and repeat modes. */
    suspend fun saveModes(shuffle: Boolean, repeat: Repeat) = store.transaction { db -> db.putModes(shuffle, repeat) }

    /** Updates only where in the queue playback is, which changes far more often than the queue. */
    suspend fun savePosition(index: Int, positionMs: Long) = store.transaction { db ->
        db.putState(KEY_INDEX, index.toLong())
        db.putState(KEY_POSITION, positionMs)
    }

    /** Where each long track was left, by song id. */
    suspend fun resumePositions(): Map<String, Long> = store.run { db ->
        db.rawQuery("SELECT song_id, position_ms FROM resume_positions", null).all { it.getString(0) to it.getLong(1) }.toMap()
    }

    /** Keeps where the track [songId] was left, and only the [keep] most recent such places. */
    suspend fun keepResume(songId: String, positionMs: Long, keep: Int) = store.transaction { db ->
        db.insertWithOnConflict(
            "resume_positions",
            null,
            ContentValues().apply {
                put("song_id", songId)
                put("position_ms", positionMs)
                put("saved_at", System.currentTimeMillis())
            },
            SQLiteDatabase.CONFLICT_REPLACE,
        )
        db.execSQL(
            "DELETE FROM resume_positions WHERE song_id NOT IN " +
                "(SELECT song_id FROM resume_positions ORDER BY saved_at DESC LIMIT $keep)",
        )
    }

    suspend fun forgetResume(songId: String) = store.run { db -> db.delete("resume_positions", "song_id = ?", arrayOf(songId)) }

    /** The saved queue, or null when there is none. */
    suspend fun load(): QueueSnapshot? = store.run { db ->
        val songs = db.rawQuery("SELECT $SONG_COLUMNS FROM queue q JOIN songs s ON s.id = q.song_id ORDER BY q.position", null)
            .all { it.readSong() }
        if (songs.isEmpty()) return@run null
        val index = db.state(KEY_INDEX).toInt().coerceIn(songs.indices)
        val repeat = Repeat.entries.getOrElse(db.state(KEY_REPEAT).toInt()) { Repeat.Off }
        QueueSnapshot(songs, index, db.state(KEY_POSITION).coerceAtLeast(0), db.state(KEY_SHUFFLE) == 1L, repeat)
    }

    private fun SQLiteDatabase.putModes(shuffle: Boolean, repeat: Repeat) {
        putState(KEY_SHUFFLE, if (shuffle) 1 else 0)
        putState(KEY_REPEAT, repeat.ordinal.toLong())
    }

    private fun SQLiteDatabase.putState(key: String, value: Long) {
        insertWithOnConflict(
            "queue_state",
            null,
            ContentValues().apply {
                put("key", key)
                put("value", value)
            },
            SQLiteDatabase.CONFLICT_REPLACE,
        )
    }

    private fun SQLiteDatabase.state(key: String): Long =
        rawQuery("SELECT value FROM queue_state WHERE key = ?", arrayOf(key)).all { it.getLong(0) }.firstOrNull() ?: 0

    private companion object {
        const val KEY_INDEX = "index"
        const val KEY_POSITION = "position_ms"
        const val KEY_SHUFFLE = "shuffle"
        // Repeat's ordinal: off, all, one.
        const val KEY_REPEAT = "repeat"
    }
}
