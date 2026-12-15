package app.hihu.music.lrclib

import app.hihu.music.LyricLine
import app.hihu.music.Lyrics
import app.hihu.music.LyricsProvider
import app.hihu.music.Song
import com.grack.nanojson.JsonArray
import com.grack.nanojson.JsonObject
import com.grack.nanojson.JsonParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import kotlin.math.abs

/**
 * Lyrics from LRCLIB (lrclib.net), a free and open lyrics database that needs no account.
 * Only the title, artist, album and length of the song are sent. YouTube titles are cleaned first, so
 * "Faint (Official Music Video)" is looked up as "Faint". Many songs have every word timed, which
 * comes with the lines. [version] is Hihu's, for the user agent.
 */
class Lrclib(version: String) : LyricsProvider {
    // LRCLIB asks clients to name themselves; this names the app and nothing about the user.
    private val userAgent = "Hihu/$version"

    override suspend fun lyrics(song: Song): Lyrics? = withContext(Dispatchers.IO) {
        val (title, artist) = clean(song)
        val seconds = song.durationMs / 1000
        // An album named differently there hides the song, so it is asked for once more without:
        // the search after that answers with whole lyrics of twenty songs, far more to fetch.
        exact(title, artist, song.album, seconds)
            ?: song.album?.let { exact(title, artist, null, seconds) }
            ?: search(title, artist, seconds)
    }

    /** LRCLIB's exact lookup, which also matches on length within a couple of seconds. */
    private fun exact(title: String, artist: String?, album: String?, seconds: Long): Lyrics? {
        if (artist == null || seconds <= 0) return null
        val query = buildList {
            add("track_name" to title)
            add("artist_name" to artist)
            if (album != null) add("album_name" to album)
            add("duration" to seconds.toString())
        }
        val body = get("/api/get", query) ?: return null
        return toLyrics(JsonParser.`object`().from(body), seconds)
    }

    /** A looser search, keeping the hit closest in length to the song. */
    private fun search(title: String, artist: String?, seconds: Long): Lyrics? {
        val query = buildList {
            add("track_name" to title)
            if (artist != null) add("artist_name" to artist)
        }
        val body = get("/api/search", query) ?: return null
        val hits: JsonArray = JsonParser.array().from(body)
        val entries = hits.filterIsInstance<JsonObject>()
        // With no length to go by, the first hit is the likeliest, not the shortest.
        // A hit marked instrumental or without words gives way to the next one.
        if (seconds <= 0) return entries.firstNotNullOfOrNull { toLyrics(it, seconds) }
        return entries
            .filter { abs(it.getDouble("duration") - seconds) <= MAX_LENGTH_GAP_S }
            .sortedWith(
                // One with its words timed for this length comes before the others of this length.
                compareByDescending<JsonObject> { it.getBoolean("hasWordSync", false) && sameLength(it, seconds) }
                    .thenBy { abs(it.getDouble("duration") - seconds) },
            )
            .firstNotNullOfOrNull { toLyrics(it, seconds) }
    }

    /**
     * The lyrics in [json]. Their times are kept only when the entry is as long as the song,
     * within [SYNC_GAP_S]: a music video with an intro, a live take or an edit is longer or
     * shorter than the album track the times were set for, and every line would be off.
     */
    private fun toLyrics(json: JsonObject, seconds: Long): Lyrics? {
        if (json.getBoolean("instrumental", false)) return null
        val words = when (json.getBoolean("hasWordSync", false)) {
            true -> json.getString("lyricsfile", null)?.let(::parseLyricsfile)?.takeIf { lines -> lines.any { it.words.isNotEmpty() } }
            false -> null
        }
        val timed = words ?: json.getString("syncedLyrics", null)?.let(::parseLrc)?.takeIf { it.isNotEmpty() }
        val plain = json.getString("plainLyrics", null)?.takeIf { it.isNotBlank() }
            ?: timed?.joinToString("\n") { it.text }?.takeIf { it.isNotBlank() }
        val synced = timed?.takeIf { sameLength(json, seconds) }
        if (synced == null && plain == null) return null
        return Lyrics(synced, plain, SOURCE)
    }

    /** Whether the times in [json] fit a song of [seconds]. */
    private fun sameLength(json: JsonObject, seconds: Long): Boolean =
        seconds > 0 && abs(json.getDouble("duration", 0.0) - seconds) <= SYNC_GAP_S

    /** GETs [path] with [query]; null on 404, which is how LRCLIB says it has nothing. */
    private fun get(path: String, query: List<Pair<String, String>>): String? {
        val params = query.joinToString("&") { (k, v) -> "$k=${URLEncoder.encode(v, "UTF-8")}" }
        val connection = URL("$BASE$path?$params").openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = TIMEOUT_MS
            connection.readTimeout = TIMEOUT_MS
            connection.setRequestProperty("User-Agent", userAgent)
            return when (val code = connection.responseCode) {
                HttpURLConnection.HTTP_OK -> connection.inputStream.use { it.readBytes().toString(Charsets.UTF_8) }
                HttpURLConnection.HTTP_NOT_FOUND -> null
                else -> error("lrclib: HTTP $code")
            }
        } finally {
            connection.disconnect()
        }
    }

    private companion object {
        const val BASE = "https://lrclib.net"
        const val SOURCE = "LRCLIB"
        const val TIMEOUT_MS = 10_000
        // A music video can run a minute longer than the track; its words are still the track's.
        const val MAX_LENGTH_GAP_S = 60
        // Times set for one cut of a song only fit another that is this close in length.
        const val SYNC_GAP_S = 2
    }
}

/**
 * The title and artist to look up. YouTube titles carry noise like "(Official Video)" or
 * "Artist - Title", and channel names like "Official Arctic Monkeys".
 */
internal fun clean(song: Song): Pair<String, String?> {
    var title = song.title.replace(NOISE, "").trim()
    val artist = song.artist?.removePrefix("Official ")?.removeSuffix(" - Topic")?.trim()
    val dash = title.indexOf(" - ")
    if (dash > 0) {
        val left = title.substring(0, dash).trim()
        val right = title.substring(dash + 3).trim()
        title = when {
            artist != null && left.equals(artist, ignoreCase = true) -> right
            artist != null && right.equals(artist, ignoreCase = true) -> left
            else -> title
        }
    }
    return title.ifEmpty { song.title } to artist?.ifEmpty { null }
}

/** Bracketed parts of a title that describe the upload rather than the song. */
private val NOISE = Regex(
    """\s*[(\[][^)\]]*(official|video|lyric|audio|visuali[sz]er|mv|hd|4k|remaster)[^)\]]*[)\]]""",
    RegexOption.IGNORE_CASE,
)

/**
 * Reads LRC text: `[mm:ss.xx]line`, where a line may carry several times. An `[offset:ms]` tag
 * moves every line, a positive one earlier, as the format has it; other tags are skipped.
 */
internal fun parseLrc(text: String): List<LyricLine> {
    val shift = OFFSET.find(text)?.groupValues?.get(1)?.toLongOrNull() ?: 0L
    return text.lineSequence().flatMap { raw ->
        val times = TIME.findAll(raw).toList()
        if (times.isEmpty()) return@flatMap emptySequence()
        val words = raw.substring(times.last().range.last + 1).trim()
        times.asSequence().map { match ->
            val (min, sec, frac) = match.destructured
            val ms = min.toLong() * 60_000 + sec.toLong() * 1000 + frac.padEnd(3, '0').take(3).toLong()
            LyricLine((ms - shift).coerceAtLeast(0), words)
        }
    }.sortedBy { it.timeMs }.toList()
}

private val OFFSET = Regex("""\[offset:\s*([+-]?\d+)\s*]""", RegexOption.IGNORE_CASE)

private val TIME = Regex("""\[(\d{1,3}):(\d{2})[.:](\d{1,3})]""")
