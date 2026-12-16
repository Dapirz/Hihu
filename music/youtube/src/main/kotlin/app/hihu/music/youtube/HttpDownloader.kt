package app.hihu.music.youtube

import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.downloader.Request
import org.schabi.newpipe.extractor.downloader.Response
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicReference

/**
 * The HTTP client NewPipeExtractor runs its requests through, on the platform's own
 * HttpURLConnection so no extra HTTP library ships in the app.
 */
internal class HttpDownloader : Downloader() {

    /** Whether this thread only wants a song's streams; see [streamsOnly]. */
    private val playing = ThreadLocal<Boolean>()

    /** YouTube's answer naming this run's anonymous visitor to its player; see [visitor]. */
    private val visitorAnswer = AtomicReference<Response?>()

    /**
     * The anonymous visitor the streams are asked for as, or null before the first. NewPipe asks to
     * be a new one for every song, and YouTube cuts about a third of them off after the first
     * megabyte of each song, so one that works is kept, in memory only. [forgetVisitor] lets it go.
     */
    val visitor: Any? get() = visitorAnswer.get()

    /** Lets go of visitor [used], once YouTube refused it; one that has taken its place stays. */
    fun forgetVisitor(used: Any?) {
        visitorAnswer.get()?.takeIf { it === used }?.let { visitorAnswer.compareAndSet(it, null) }
    }

    /**
     * Runs [block], in which NewPipe opens a video for its streams alone. What it also asks for, the
     * page around the video, takes three times as long as the streams and is left out.
     */
    fun <T> streamsOnly(block: () -> T): T {
        playing.set(true)
        try {
            return block()
        } finally {
            playing.remove()
        }
    }

    override fun execute(request: Request): Response {
        val url = URL(request.url())
        val player = request.headers()["User-Agent"].orEmpty().any { PLAYER_CLIENT in it }
        if (player && url.path.endsWith("/visitor_id")) {
            visitorAnswer.get()?.let { return it }
            return fetch(request).also { if (it.responseCode() == HttpURLConnection.HTTP_OK) visitorAnswer.set(it) }
        }
        if (playing.get() == true && !player) when {
            url.path.endsWith("/next") -> return Response(HttpURLConnection.HTTP_OK, "", emptyMap(), NOTHING, request.url())
            // NewPipe goes on without these.
            url.path.endsWith("/visitor_id") || url.path.endsWith("/player") -> throw IOException("youtube: not needed for the streams")
        }
        return fetch(request)
    }

    private fun fetch(request: Request): Response {
        val connection = URL(request.url()).openConnection() as HttpURLConnection
        try {
            connection.requestMethod = request.httpMethod()
            connection.connectTimeout = TIMEOUT_MS
            connection.readTimeout = TIMEOUT_MS
            connection.setRequestProperty("User-Agent", USER_AGENT)
            request.headers().forEach { (name, values) ->
                values.forEachIndexed { i, value ->
                    if (i == 0) connection.setRequestProperty(name, value) else connection.addRequestProperty(name, value)
                }
            }
            request.dataToSend()?.let { body ->
                connection.doOutput = true
                connection.outputStream.use { it.write(body) }
            }

            val code = connection.responseCode
            if (code == HTTP_TOO_MANY_REQUESTS) {
                throw ReCaptchaException("youtube: rate limited", request.url())
            }
            val stream = if (code >= HttpURLConnection.HTTP_BAD_REQUEST) connection.errorStream else connection.inputStream
            val body = stream?.use { it.readBytes().toString(Charsets.UTF_8) }.orEmpty()
            val headers = connection.headerFields.filterKeys { it != null }
            return Response(code, connection.responseMessage, headers, body, connection.url.toString())
        } finally {
            connection.disconnect()
        }
    }

    companion object {
        /** The desktop browser NewPipe itself presents as; web stream URLs expect the same. */
        const val USER_AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:140.0) Gecko/20100101 Firefox/140.0"
        private const val TIMEOUT_MS = 20_000

        /** In the user agent of the client NewPipe takes the streams from. */
        private const val PLAYER_CLIENT = "visionos"

        /** An answer with nothing in it, as long as NewPipe wants one to be at least. */
        private val NOTHING = "{" + " ".repeat(64) + "}"
        private const val HTTP_TOO_MANY_REQUESTS = 429
    }
}
