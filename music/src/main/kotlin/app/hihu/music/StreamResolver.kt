package app.hihu.music

/**
 * Turns a provider's song URI (for example `hihu-yt://<id>`) into something the player can open.
 * The player calls [resolve] on its loading thread every time it opens the song, so an
 * implementation caches what it can.
 */
interface StreamResolver {
    /** The URI scheme of the songs this resolver handles. */
    val scheme: String

    /** Blocks until the stream for [uri] is known. Throws when it cannot be played. */
    fun resolve(uri: String): ResolvedStream

    /** Like [resolve], for keeping the song: a download may want another quality than playing does. */
    fun resolveForDownload(uri: String): ResolvedStream = resolve(uri)

    /**
     * Forgets what [resolve] cached for [uri], after the server refused it, so the next call
     * asks the provider again instead of handing back the same dead URL.
     */
    fun invalidate(uri: String) {}

    /**
     * Forgets every cached stream, for when the phone moves to another network: a provider may
     * tie its stream URLs to the address that asked for them.
     */
    fun invalidateAll() {}
}

/**
 * Thrown by [StreamResolver.resolve] for a song that is a live broadcast, asked for as a plain
 * file. The player opens it again as a live stream, under [LiveStreams.uriOf].
 */
class LiveStreamException(val uri: String) : java.io.IOException("the song is a live broadcast")

/**
 * Thrown by [StreamResolver.resolve] for a live broadcast, asked for under [LiveStreams.uriOf],
 * that has ended. The player opens it again under its own URI, as the recording it leaves.
 */
class LiveStreamEndedException(val uri: String) : java.io.IOException("the live broadcast has ended")

/**
 * Thrown by [StreamResolver.resolve] when the provider turns this network away for now, whatever
 * the song. Not an [java.io.IOException] on purpose: ExoPlayer's loader tries those again several
 * times by itself, but fails at once on others, wrapped in an `UnexpectedLoaderException` with the
 * error code `IO_UNSPECIFIED`.
 */
class StreamsRefusedException(message: String, cause: Throwable) : RuntimeException(message, cause)

/**
 * The URI a live broadcast is opened under: the song's own URI with a marker, so the resolver
 * hands back the broadcast's HLS playlist instead of a file.
 */
object LiveStreams {
    private const val MARK = "?live=1"

    fun uriOf(uri: String): String = if (isLive(uri)) uri else uri + MARK

    fun isLive(uri: String): Boolean = uri.endsWith(MARK)

    /** The song's own URI, without the marker. */
    fun plain(uri: String): String = uri.removeSuffix(MARK)
}

/** A playable URL and the HTTP headers the server expects with it. */
data class ResolvedStream(val url: String, val headers: Map<String, String> = emptyMap())
