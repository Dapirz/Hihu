package app.hihu.music.youtube

import com.grack.nanojson.JsonObject
import com.grack.nanojson.JsonParser
import com.grack.nanojson.JsonWriter
import org.schabi.newpipe.extractor.services.youtube.ItagItem
import java.net.HttpURLConnection
import java.net.URL

/**
 * A second way to a video's streams, for when NewPipeExtractor's fails: YouTube's player asked as
 * an older visionOS app, which is answered with plain audio URLs. No account is sent, and each call
 * is a new anonymous visitor, kept nowhere.
 */
internal object YouTubeOtherClient {

    /** What a stream URL from [audio] is to be asked with. */
    const val USER_AGENT =
        "Mozilla/5.0 (Macintosh; Intel Mac OS X 14_6) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/17.5 Safari/605.1.15"

    /**
     * One audio stream: its URL, its format number (itag), whether it is M4A, and the bitrate
     * NewPipe's table names for that itag, so both ways choose between the same figures.
     */
    class Format(val url: String, val itag: Int, val mp4: Boolean, val bitrate: Int)

    /** YouTube turned the request away, for [reason], whatever the video. */
    class Refused(val reason: String) : Exception("youtube: the other client was refused: $reason")

    /**
     * The audio streams of [videoId], asked from [country]. Blocks on the network. Throws [Refused]
     * when YouTube turns this network away, and anything else when this way gives nothing to play,
     * as for a live broadcast.
     */
    fun audio(videoId: String, country: String): List<Format> {
        var answer = ask(videoId, country)
        // Now and then a request is turned down as a bad one; it is made again, once.
        if (answer.first == HttpURLConnection.HTTP_BAD_REQUEST) answer = ask(videoId, country)
        val json = JsonParser.`object`().from(body(answer))

        val playability = json.getObject("playabilityStatus")
        val status = playability.getString("status", "")
        // The bot check comes under more than one status, so its reason is what tells it.
        if (playability.getString("reason", "").contains(BOT_CHECK, ignoreCase = true)) throw Refused("$status, bot check")
        if (status == "LOGIN_REQUIRED") throw Refused(status)
        check(status == "OK") { "youtube: the other client answered $status" }
        val details = json.getObject("videoDetails")
        // YouTube may answer with another video in place of the one asked for.
        check(details.getString("videoId") == videoId) { "youtube: the other client answered for another video" }
        check(!details.getBoolean("isLive")) { "youtube: the other client gives no broadcasts" }

        val formats = json.getObject("streamingData").getArray("adaptiveFormats").filterIsInstance<JsonObject>()
            .filter { it.getString("mimeType", "").startsWith("audio/") && it.has("url") }
            // Evened-out and dubbed tracks are not the song as released.
            .filterNot { it.getBoolean("isDrc") }
            .filterNot { it.has("audioTrack") && !it.getObject("audioTrack").getBoolean("audioIsDefault", true) }
            // NewPipe's way offers no others, and has no figure to compare them by.
            .filter { ItagItem.isSupported(it.getInt("itag")) }
            .map {
                val itag = it.getInt("itag")
                Format(
                    url = it.getString("url"),
                    itag = itag,
                    mp4 = it.getString("mimeType").startsWith("audio/mp4"),
                    bitrate = ItagItem.getItag(itag).averageBitrate,
                )
            }
        check(formats.isNotEmpty()) { "youtube: the other client gave no audio" }
        return formats
    }

    /** A new visitor's question to the player about [videoId]: the HTTP status and the answer. */
    private fun ask(videoId: String, country: String): Pair<Int, String> {
        val named = post("visitor_id", request(country, visitor = null, videoId = null), visitor = null)
        val visitor = JsonParser.`object`().from(body(named)).getObject("responseContext").getString("visitorData")
        checkNotNull(visitor) { "youtube: the other client was given no visitor" }
        return post("player", request(country, visitor, videoId), visitor)
    }

    /** The answer in [response], when its status says there is one. */
    private fun body(response: Pair<Int, String>): String {
        val (code, body) = response
        if (code == HTTP_TOO_MANY_REQUESTS) throw Refused("HTTP $code")
        check(code == HttpURLConnection.HTTP_OK) { "youtube: the other client answered HTTP $code" }
        return body
    }

    private fun request(country: String, visitor: String?, videoId: String?): String {
        val json = JsonWriter.string().`object`()
            .`object`("context").`object`("client")
            .value("clientName", CLIENT_NAME)
            .value("clientVersion", CLIENT_VERSION)
            .value("deviceMake", "Apple")
            .value("deviceModel", "RealityDevice14,1")
            .value("osName", "VISION_OS")
            .value("osVersion", "1.3")
            .value("platform", "MOBILE")
            .value("hl", "en")
            .value("gl", country)
        if (visitor != null) json.value("visitorData", visitor)
        json.end().end()
        if (videoId != null) {
            json.value("videoId", videoId)
                .value("contentCheckOk", true)
                .value("racyCheckOk", true)
        }
        return json.end().done()
    }

    private fun post(endpoint: String, body: String, visitor: String?): Pair<Int, String> {
        val connection = URL("$API$endpoint?prettyPrint=false").openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "POST"
            connection.doOutput = true
            connection.connectTimeout = TIMEOUT_MS
            connection.readTimeout = TIMEOUT_MS
            connection.setRequestProperty("Content-Type", "application/json")
            connection.setRequestProperty("User-Agent", USER_AGENT)
            connection.setRequestProperty("X-YouTube-Client-Name", CLIENT_ID)
            connection.setRequestProperty("X-YouTube-Client-Version", CLIENT_VERSION)
            connection.setRequestProperty("X-Goog-Api-Format-Version", "2")
            if (visitor != null) connection.setRequestProperty("X-Goog-Visitor-Id", visitor)
            connection.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            val code = connection.responseCode
            if (code != HttpURLConnection.HTTP_OK) return code to ""
            return code to connection.inputStream.use { it.readBytes().toString(Charsets.UTF_8) }
        } finally {
            connection.disconnect()
        }
    }

    private const val API = "https://youtubei.googleapis.com/youtubei/v1/"
    private const val CLIENT_NAME = "VISIONOS"
    private const val CLIENT_ID = "101"
    private const val CLIENT_VERSION = "0.1"
    private const val TIMEOUT_MS = 10_000
    private const val HTTP_TOO_MANY_REQUESTS = 429

    /** In the reason YouTube gives a request it takes for a bot's; the words before it vary. */
    private const val BOT_CHECK = "not a bot"
}
