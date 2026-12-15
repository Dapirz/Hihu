package app.hihu.storage

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import android.database.sqlite.SQLiteOpenHelper

/**
 * The one SQLite file, `hihu.db`, on the platform's own SQLite so no database library ships in
 * the app. This class owns the schema and its upgrades; the queries live in `state`.
 *
 * `songs` keeps a copy of every song the other tables point at, so a favourite or a playlist
 * still shows its title and cover when the provider is offline.
 */
class HihuDatabase(context: Context) : SQLiteOpenHelper(context, NAME, null, VERSION) {

    override fun onConfigure(db: SQLiteDatabase) {
        db.setForeignKeyConstraintsEnabled(true)
    }

    override fun onCreate(db: SQLiteDatabase) {
        SCHEMA.forEach(db::execSQL)
        MIGRATIONS.values.flatten().forEach(db::execSQL)
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        // A version with no migration fails here, at once, rather than leave the schema behind.
        for (version in oldVersion + 1..newVersion) MIGRATIONS.getValue(version).forEach { statement ->
            try {
                db.execSQL(statement)
            } catch (e: SQLiteException) {
                // Already there after an older Hihu ran on this database (see onDowngrade).
                val message = e.message.orEmpty()
                if ("already exists" !in message && "duplicate column name" !in message) throw e
            }
        }
    }

    /**
     * An older Hihu installed over a newer one keeps the newer tables: every change is an addition,
     * which the older code does not read. Without this, Android refuses to open the database.
     */
    override fun onDowngrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit

    private companion object {
        const val NAME = "hihu.db"
        const val VERSION = 12

        val SCHEMA = listOf(
            """
            CREATE TABLE songs (
                id TEXT PRIMARY KEY,
                title TEXT NOT NULL,
                artist TEXT,
                album TEXT,
                duration_ms INTEGER NOT NULL,
                uri TEXT NOT NULL,
                artwork_uri TEXT
            )
            """,
            """
            CREATE TABLE favorites (
                song_id TEXT PRIMARY KEY REFERENCES songs(id),
                added_at INTEGER NOT NULL
            )
            """,
            """
            CREATE TABLE playlists (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                name TEXT NOT NULL,
                created_at INTEGER NOT NULL
            )
            """,
            """
            CREATE TABLE playlist_songs (
                playlist_id INTEGER NOT NULL REFERENCES playlists(id) ON DELETE CASCADE,
                song_id TEXT NOT NULL REFERENCES songs(id),
                position INTEGER NOT NULL,
                PRIMARY KEY (playlist_id, song_id)
            )
            """,
            "CREATE INDEX playlist_songs_order ON playlist_songs(playlist_id, position)",
            """
            CREATE TABLE history (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                song_id TEXT NOT NULL REFERENCES songs(id),
                played_at INTEGER NOT NULL
            )
            """,
            "CREATE INDEX history_recent ON history(played_at)",
            """
            CREATE TABLE queue (
                position INTEGER PRIMARY KEY,
                song_id TEXT NOT NULL REFERENCES songs(id)
            )
            """,
            """
            CREATE TABLE queue_state (
                key TEXT PRIMARY KEY,
                value INTEGER NOT NULL
            )
            """,
        )

        /** What each version adds to the one before, so an installed app upgrades in order. */
        val MIGRATIONS = mapOf(
            2 to listOf(
                """
                CREATE TABLE downloads (
                    song_id TEXT PRIMARY KEY REFERENCES songs(id),
                    added_at INTEGER NOT NULL
                )
                """,
            ),
            3 to listOf(
                """
                CREATE TABLE search_history (
                    query TEXT PRIMARY KEY COLLATE NOCASE,
                    searched_at INTEGER NOT NULL
                )
                """,
            ),
            4 to listOf(
                // Hearts given or taken away while signed in, waiting to reach the account.
                """
                CREATE TABLE like_queue (
                    song_id TEXT PRIMARY KEY REFERENCES songs(id),
                    liked INTEGER NOT NULL,
                    queued_at INTEGER NOT NULL
                )
                """,
            ),
            5 to listOf(
                // How much later (or, negative, earlier) to show a song's synced lyrics.
                """
                CREATE TABLE lyrics_offsets (
                    song_id TEXT PRIMARY KEY,
                    offset_ms INTEGER NOT NULL
                )
                """,
            ),
            6 to listOf(
                // Songs the user asked never to hear again; the radio and Home leave them out.
                """
                CREATE TABLE hidden_songs (
                    song_id TEXT PRIMARY KEY REFERENCES songs(id),
                    hidden_at INTEGER NOT NULL
                )
                """,
            ),
            7 to listOf(
                // Albums and playlists played from, for Home's "Played lately". A YouTube one is
                // kept whole; a local playlist only by its id, so a rename or delete shows at once.
                """
                CREATE TABLE recent_sources (
                    key TEXT PRIMARY KEY,
                    kind TEXT NOT NULL,
                    ref TEXT NOT NULL,
                    title TEXT,
                    subtitle TEXT,
                    artwork TEXT,
                    played_at INTEGER NOT NULL
                )
                """,
            ),
            8 to listOf(
                // The lyrics of downloaded songs, so they show offline. Both texts null: the song
                // has none. Synced lines are "milliseconds<TAB>text", one per line.
                """
                CREATE TABLE saved_lyrics (
                    song_id TEXT PRIMARY KEY,
                    synced TEXT,
                    plain TEXT,
                    source TEXT,
                    saved_at INTEGER NOT NULL
                )
                """,
                // Where a long track was left, so it carries on from there when played again.
                """
                CREATE TABLE resume_positions (
                    song_id TEXT PRIMARY KEY,
                    position_ms INTEGER NOT NULL,
                    saved_at INTEGER NOT NULL
                )
                """,
            ),
            9 to listOf(
                // Artists whose songs never come up in a radio, autoplay or on Home, by name as
                // credited, matched in any case.
                """
                CREATE TABLE hidden_artists (
                    name TEXT PRIMARY KEY COLLATE NOCASE,
                    hidden_at INTEGER NOT NULL
                )
                """,
            ),
            10 to listOf(
                // How long each song was heard on each day, the day counted from 1970-01-01 in the
                // phone's time zone; kept for the listening statistics.
                """
                CREATE TABLE listening (
                    day INTEGER NOT NULL,
                    song_id TEXT NOT NULL REFERENCES songs(id),
                    ms INTEGER NOT NULL,
                    PRIMARY KEY (day, song_id)
                )
                """,
            ),
            11 to listOf(
                // The chapters of downloaded songs, so they show offline: "milliseconds<TAB>title",
                // one per line; empty when the song has none.
                """
                CREATE TABLE saved_chapters (
                    song_id TEXT PRIMARY KEY,
                    chapters TEXT NOT NULL,
                    saved_at INTEGER NOT NULL
                )
                """,
            ),
            12 to listOf(
                // When each word of the synced lines is sung, one row per line of "synced", in the
                // form `state.WordTimes` writes; null when only the lines are timed.
                "ALTER TABLE saved_lyrics ADD COLUMN words TEXT",
            ),
        )
    }
}
