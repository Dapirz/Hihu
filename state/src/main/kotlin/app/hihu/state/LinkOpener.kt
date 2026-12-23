package app.hihu.state

import android.net.Uri
import android.util.Log
import app.hihu.music.Collection
import app.hihu.music.ContentUnavailable
import app.hihu.music.PlaylistLinks
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** Why a link from another app did not open. */
enum class LinkFailure {
    /** The song or playlist is private, deleted or blocked here. */
    Unavailable,

    /** It could not be read, most likely for want of a connection. */
    Network,

    /** A YouTube link to something Hihu does not open, such as a channel. */
    NotSupported,
}

/** Where opening a link is. */
sealed interface LinkState {
    data object Idle : LinkState

    /** The song or playlist is being read. */
    data object Opening : LinkState

    data class Failed(val reason: LinkFailure) : LinkState
}

/** What a link opened, for the UI to show. */
sealed interface LinkTarget {
    /** A song, already playing: the full player is to be shown. */
    data object Player : LinkTarget

    /** A playlist or album, whose page is to be opened without playing it. */
    data class Page(val collection: Collection) : LinkTarget
}

/**
 * Opens the YouTube and YouTube Music links other apps send: a song starts with its radio, a
 * playlist or album is handed to the UI through [target]. Any app can send anything here, so what
 * is too long or not a link Hihu knows is left alone. A newer link replaces the one still opening.
 * The link is never logged.
 */
class LinkOpener(
    private val links: PlaylistLinks,
    private val radio: Radio,
    private val importer: PlaylistImport,
    private val scope: CoroutineScope,
) {
    private val _state = MutableStateFlow<LinkState>(LinkState.Idle)
    val state: StateFlow<LinkState> = _state.asStateFlow()

    private val _target = MutableStateFlow<LinkTarget?>(null)

    /** What the last link opened, until the UI takes it with [takeTarget]. */
    val target: StateFlow<LinkTarget?> = _target.asStateFlow()

    private var job: Job? = null
    private var last: String? = null

    /** Opens the [link] the user tapped in another app. Anything but a YouTube link is ignored. */
    fun view(link: String) {
        if (link.length > MAX_LINK || shapeOf(link) == null) return
        open(link)
    }

    /**
     * Takes [text] shared from another app: a YouTube song link in it opens like a tapped one, and
     * anything else is offered to the playlist import.
     */
    fun share(text: String) {
        if (text.length > MAX_TEXT) return
        val link = linkIn(text) ?: return
        if (link.length <= MAX_LINK && shapeOf(link) == Shape.Song) {
            open(link)
            return
        }
        cancel()
        importer.offer(text)
    }

    /** Tries the link that failed again. */
    fun retry() {
        last?.let(::open)
    }

    /** Stops opening, or forgets a failure. */
    fun cancel() {
        job?.cancel()
        job = null
        _state.value = LinkState.Idle
        _target.value = null
    }

    /** The UI has taken the [target]. */
    fun takeTarget() {
        _target.value = null
    }

    private fun open(link: String) {
        cancel()
        last = link
        val shape = shapeOf(link)
        if (shape == null || shape == Shape.Other) {
            _state.value = LinkState.Failed(LinkFailure.NotSupported)
            return
        }
        _state.value = LinkState.Opening
        job = scope.launch {
            val next = try {
                val target = when (shape == Shape.Song) {
                    true -> links.song(link)?.let { song ->
                        // The read blocks and cannot be interrupted; a cancelled one must not play.
                        ensureActive()
                        radio.start(song)
                        LinkTarget.Player
                    }
                    false -> links.playlist(link)?.let { LinkTarget.Page(it.collection) }
                }
                ensureActive()
                _target.value = target
                when (target == null) {
                    true -> LinkState.Failed(LinkFailure.NotSupported)
                    false -> LinkState.Idle
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: ContentUnavailable) {
                // Only the kind of error: its message may carry the link.
                Log.w(TAG, "link: what it points at is unavailable")
                LinkState.Failed(LinkFailure.Unavailable)
            } catch (e: Exception) {
                Log.w(TAG, "link: cannot open: ${e.javaClass.simpleName}")
                LinkState.Failed(LinkFailure.Network)
            }
            // A read that fails after it was cancelled throws its own error, which is no news by then.
            ensureActive()
            _state.value = next
        }
    }

    /** What a link is, as far as its shape tells without the network. */
    private enum class Shape { Song, Playlist, Other }

    /**
     * The shape of [link], or null when it is not a web link to YouTube. A link naming both a song
     * and a playlist, as one copied while the playlist plays does, is the song.
     */
    private fun shapeOf(link: String): Shape? {
        val uri = Uri.parse(link).normalizeScheme()
        if (uri.scheme != "https" && uri.scheme != "http") return null
        if (!uri.isHierarchical) return null
        val host = uri.host?.lowercase(Locale.ROOT) ?: return null
        val path = uri.pathSegments
        if (host == SHORT_HOST) {
            return when (path.isEmpty()) {
                true -> Shape.Other
                false -> Shape.Song
            }
        }
        if (host !in HOSTS) return null
        return when (path.firstOrNull()) {
            "watch" -> if (uri.getQueryParameter("v").isNullOrEmpty()) Shape.Other else Shape.Song
            "playlist" -> if (uri.getQueryParameter("list").isNullOrEmpty()) Shape.Other else Shape.Playlist
            "shorts", "live" -> if (path.size > 1) Shape.Song else Shape.Other
            else -> Shape.Other
        }
    }

    private companion object {
        const val TAG = "Hihu"
        const val SHORT_HOST = "youtu.be"
        val HOSTS = setOf("music.youtube.com", "www.youtube.com", "youtube.com", "m.youtube.com")

        /** Far longer than any real link, and than a share that wraps one in a sentence. */
        const val MAX_LINK = 2_048
        const val MAX_TEXT = 10_000
    }
}
