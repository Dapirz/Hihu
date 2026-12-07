package app.hihu.state

import android.os.SystemClock
import app.hihu.music.Song
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.ZoneId

/** How far back the listening statistics look. */
enum class StatsPeriod(val days: Long?) { Week(7), Month(30), Year(365), All(null) }

/**
 * What the statistics show for one [period]: the time listened, on how many days, the songs and
 * artists listened to longest, and the streak of days in a row with music, which counts the days
 * of the play history too, so it does not start from nothing.
 */
data class ListeningStats(
    val period: StatsPeriod,
    val totalMs: Long,
    val days: Int,
    val songs: List<Pair<Song, Long>>,
    val artists: List<Pair<String, Long>>,
    /** Days in a row up to today, or up to yesterday while today has no music yet. */
    val streak: Int,
    val longestStreak: Int,
    val listenedToday: Boolean,
)

/**
 * Counts how long each song is actually heard, per day, kept on the phone for as long as Hihu is
 * installed, and reads the statistics back. Time is counted while the song plays, whatever its
 * speed, and saved every minute, so little is lost if Hihu is closed.
 */
class Listening(private val store: Store, playback: Playback, private val scope: CoroutineScope) {
    private val _stats = MutableStateFlow<ListeningStats?>(null)
    val stats: StateFlow<ListeningStats?> = _stats.asStateFlow()

    private var loading: Job? = null
    private var ticking: Job? = null

    /** The song heard now and since when, by the clock that does not jump; null while nothing plays. */
    private var heard: Song? = null
    private var since = 0L

    init {
        scope.launch {
            playback.state
                .map { it.song.takeIf { _ -> it.isPlaying && !it.live } }
                .distinctUntilChanged { a, b -> a?.id == b?.id }
                .collect { song ->
                    save()
                    heard = song
                    since = SystemClock.elapsedRealtime()
                    ticking?.cancel()
                    if (song != null) ticking = scope.launch {
                        while (isActive) {
                            delay(SAVE_EVERY_MS)
                            save()
                        }
                    }
                }
        }
    }

    /** Adds the time [heard] has played since it was last saved to today's count. */
    private fun save() {
        val song = heard ?: return
        val now = SystemClock.elapsedRealtime()
        val wall = System.currentTimeMillis()
        val ms = now - since
        since = now
        if (ms <= 0) return
        // Time that runs past midnight is split between the two days.
        val zone = ZoneId.systemDefault()
        val today = LocalDate.now(zone)
        val midnight = today.atStartOfDay(zone).toInstant().toEpochMilli()
        val before = (midnight - (wall - ms)).coerceIn(0, ms)
        val parts = listOf(today.toEpochDay() - 1 to before, today.toEpochDay() to ms - before).filter { it.second > 0 }
        scope.launch {
            store.transaction { db ->
                db.putSong(song)
                for ((day, part) in parts) {
                    // Two steps, since Android 10's SQLite has no upsert.
                    db.execSQL("INSERT OR IGNORE INTO listening (day, song_id, ms) VALUES (?, ?, 0)", arrayOf<Any>(day, song.id))
                    db.execSQL("UPDATE listening SET ms = ms + ? WHERE day = ? AND song_id = ?", arrayOf<Any>(part, day, song.id))
                }
            }
        }
    }

    /** Reads the statistics for [period] into [stats]; a newer call replaces this one. */
    fun load(period: StatsPeriod) {
        save()
        loading?.cancel()
        loading = scope.launch { _stats.value = read(period) }
    }

    private suspend fun read(period: StatsPeriod): ListeningStats {
        val today = today()
        val from = period.days?.let { today - it + 1 } ?: Long.MIN_VALUE
        return store.run { db ->
            val args = arrayOf(from.toString())
            val (total, days) = db.rawQuery(
                """
                SELECT COALESCE(SUM(t), 0), COALESCE(SUM(t >= $MIN_DAY_MS), 0)
                FROM (SELECT SUM(ms) AS t FROM listening WHERE day >= ? GROUP BY day)
                """,
                args,
            ).use { c -> c.moveToFirst(); c.getLong(0) to c.getInt(1) }
            val songs = db.rawQuery(
                """
                SELECT $SONG_COLUMNS, l.total FROM songs s
                JOIN (SELECT song_id, SUM(ms) AS total FROM listening WHERE day >= ? GROUP BY song_id) l ON l.song_id = s.id
                ORDER BY l.total DESC LIMIT $TOP
                """,
                args,
            ).all { it.readSong() to it.getLong(it.columnCount - 1) }
            val credits = db.rawQuery(
                """
                SELECT s.artist, SUM(l.ms) FROM listening l JOIN songs s ON s.id = l.song_id
                WHERE l.day >= ? AND s.artist IS NOT NULL GROUP BY s.artist
                """,
                args,
            ).all { it.getString(0) to it.getLong(1) }
            // A credit like "A, B" counts for its first name, the one the song is mostly by, when
            // that name is credited on its own somewhere too. Otherwise it is one name, like
            // "Simon & Garfunkel", and is kept whole.
            val alone = db.rawQuery("SELECT DISTINCT artist FROM songs WHERE artist IS NOT NULL", null)
                .all { it.getString(0).trim().lowercase() }
                .toSet()
            val artists = credits
                .groupBy({ (credit, _) -> artistOf(credit, alone) }, { it.second })
                .mapValues { it.value.sum() }
                .filterKeys { it.isNotEmpty() }
                .entries.sortedByDescending { it.value }
                .take(TOP)
                .map { it.key to it.value }
            // Every day with music: a minute heard, or a song started in the play history.
            val zone = ZoneId.systemDefault()
            val listened = db.rawQuery("SELECT day FROM listening GROUP BY day HAVING SUM(ms) >= $MIN_DAY_MS", null).all { it.getLong(0) }
            val played = db.rawQuery("SELECT played_at FROM history", null).all {
                java.time.Instant.ofEpochMilli(it.getLong(0)).atZone(zone).toLocalDate().toEpochDay()
            }
            val musicDays = (listened + played).toSortedSet()
            ListeningStats(
                period = period,
                totalMs = total,
                days = days,
                songs = songs,
                artists = artists,
                streak = streak(musicDays, today),
                longestStreak = longest(musicDays),
                listenedToday = today in musicDays,
            )
        }
    }

    /** Who [credit] counts for: its first name when that is credited [alone] too, else the whole credit. */
    private fun artistOf(credit: String, alone: Set<String>): String {
        val first = credit.split(", ", " & ", " feat. ", " ft. ").first().trim()
        return when (first.lowercase() in alone) {
            true -> first
            false -> credit.split(" feat. ", " ft. ").first().trim()
        }
    }

    /** Days in a row ending today, or yesterday when today has none yet. */
    private fun streak(days: Set<Long>, today: Long): Int {
        var day = if (today in days) today else today - 1
        var count = 0
        while (day in days) {
            count++
            day--
        }
        return count
    }

    private fun longest(days: java.util.SortedSet<Long>): Int {
        var best = 0
        var run = 0
        var last: Long? = null
        for (day in days) {
            run = if (last != null && day == last + 1) run + 1 else 1
            best = maxOf(best, run)
            last = day
        }
        return best
    }

    private fun today(): Long = LocalDate.now().toEpochDay()

    private companion object {
        const val SAVE_EVERY_MS = 60_000L
        const val TOP = 5
        /** Less than this in a day, like a song skipped at once, does not count the day. */
        const val MIN_DAY_MS = 60_000L
    }
}
