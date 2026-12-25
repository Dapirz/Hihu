package app.hihu.music.youtube

import app.hihu.music.AccountProfile
import app.hihu.music.AudioQuality
import app.hihu.music.Chart
import app.hihu.music.Chapter
import app.hihu.music.ChapterSource
import app.hihu.music.Collection
import app.hihu.music.ContentUnavailable
import app.hihu.music.ForeignTrack
import app.hihu.music.SongMatch
import app.hihu.music.LinkedPlaylist
import app.hihu.music.Lyrics
import app.hihu.music.LyricsProvider
import app.hihu.music.MusicAccount
import app.hihu.music.PlaylistLinks
import app.hihu.music.ExploreFeed
import app.hihu.music.Mood
import app.hihu.music.MusicCharts
import app.hihu.music.MusicFeed
import app.hihu.music.Shelf
import app.hihu.music.CollectionKind
import app.hihu.music.MusicBrowse
import app.hihu.music.MusicRadio
import app.hihu.music.MusicSearch
import app.hihu.music.MusicVersions
import app.hihu.music.Versions
import app.hihu.music.Page
import app.hihu.music.Release
import app.hihu.music.LiveStreamEndedException
import app.hihu.music.LiveStreamException
import app.hihu.music.LiveStreams
import app.hihu.music.ResolvedStream
import app.hihu.music.SearchKind
import app.hihu.music.SearchResult
import app.hihu.music.SongLoudness
import app.hihu.music.Song
import app.hihu.music.StreamResolver
import app.hihu.music.StreamsRefusedException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.schabi.newpipe.extractor.exceptions.AccountTerminatedException
import org.schabi.newpipe.extractor.exceptions.AgeRestrictedContentException
import org.schabi.newpipe.extractor.exceptions.GeographicRestrictionException
import org.schabi.newpipe.extractor.exceptions.PaidContentException
import org.schabi.newpipe.extractor.exceptions.PrivateContentException
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException
import org.schabi.newpipe.extractor.exceptions.SignInConfirmNotBotException
import org.schabi.newpipe.extractor.exceptions.YoutubeMusicPremiumContentException
import java.io.IOException
import org.schabi.newpipe.extractor.Image
import org.schabi.newpipe.extractor.InfoItem
import org.schabi.newpipe.extractor.ListExtractor.InfoItemsPage
import org.schabi.newpipe.extractor.MediaFormat
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.channel.ChannelInfo
import org.schabi.newpipe.extractor.channel.ChannelInfoItem
import org.schabi.newpipe.extractor.channel.tabs.ChannelTabInfo
import org.schabi.newpipe.extractor.channel.tabs.ChannelTabs
import org.schabi.newpipe.extractor.localization.ContentCountry
import org.schabi.newpipe.extractor.localization.Localization
import org.schabi.newpipe.extractor.playlist.PlaylistInfo
import org.schabi.newpipe.extractor.playlist.PlaylistInfoItem
import org.schabi.newpipe.extractor.services.youtube.YoutubeParsingHelper
import org.schabi.newpipe.extractor.exceptions.ContentNotAvailableException
import org.schabi.newpipe.extractor.services.youtube.linkHandler.YoutubePlaylistLinkHandlerFactory
import org.schabi.newpipe.extractor.services.youtube.linkHandler.YoutubeSearchQueryHandlerFactory
import org.schabi.newpipe.extractor.services.youtube.linkHandler.YoutubeStreamLinkHandlerFactory
import org.schabi.newpipe.extractor.stream.DeliveryMethod
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import org.schabi.newpipe.extractor.stream.StreamType
import app.hihu.music.SessionExpired
import kotlinx.coroutines.CancellationException
import java.util.Collections
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import org.schabi.newpipe.extractor.Page as NewPipePage

/**
 * YouTube Music through NewPipeExtractor, which also deals with YouTube's stream signatures.
 * Songs carry a `hihu-yt://<videoId>` URI; [resolve] turns it into a stream URL when it plays.
 * Only audio is ever fetched, music videos included. Create one per process: NewPipe keeps its
 * settings in global state.
 */
class YouTubeMusic(
    locale: Locale = Locale.getDefault(),
    /**
     * The quality to play the song with this URI in, read every time a song is resolved, so a
     * changed setting applies to the next song.
     */
    private val quality: (uri: String) -> AudioQuality = { AudioQuality.Normal },
    /** The quality a song is downloaded in, read as each download starts. */
    private val downloadQuality: () -> AudioQuality = { AudioQuality.Normal },
) : MusicSearch, MusicBrowse, MusicRadio, MusicCharts, MusicFeed, PlaylistLinks, LyricsProvider, ChapterSource, MusicAccount, MusicVersions, SongLoudness, StreamResolver {

    private val service = ServiceList.YouTube
    private val http = HttpDownloader()
    private val resolved = ConcurrentHashMap<String, Cached>()

    private val country = locale.country.ifBlank { FALLBACK_COUNTRY }

    /**
     * The itag last given out for each song and quality this run, the oldest let go first. A song
     * resolved again, by either way, takes the same one: the same itag is the same file, so a song
     * refreshed or kept in part midway reads on from the same byte.
     */
    private val itags: MutableMap<String, Int> = Collections.synchronizedMap(
        object : LinkedHashMap<String, Int>() {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Int>): Boolean = size > ITAGS_KEPT
        },
    )

    /** The chapters of each video opened, by id, as far as they were asked for. */
    private val chaptersOf = ConcurrentHashMap<String, List<Chapter>>()

    /** Whether each video id seen is a music video (true) or a song (false). */
    private val kinds = ConcurrentHashMap<String, Boolean>()

    /** The versions found for each track id, misses too, so a track is looked up once per run. */
    private val paired = ConcurrentHashMap<String, Paired>()

    private val feed: YouTubeFeed

    /** The signed-in session's cookies, or null. Only [account] sends them; everything else stays anonymous. */
    @Volatile
    private var session: String? = null
    private val account: YouTubeFeed

    init {
        val language = locale.language.ifBlank { "en" }
        NewPipe.init(http, Localization(locale.language, country), ContentCountry(country))
        feed = YouTubeFeed(InnerTube(language, country), kinds)
        account = YouTubeFeed(InnerTube(language, country) { session }, kinds)
    }

    override val signInUrl: String = SIGN_IN_URL

    override val sessionUrl: String = MUSIC_ORIGIN

    // YouTube signs the music API with SAPISID; without it the sign-in did not finish.
    override fun isSignedIn(cookies: String): Boolean =
        InnerTube.cookie(cookies, "SAPISID") != null || InnerTube.cookie(cookies, "__Secure-3PAPISID") != null

    override fun useSession(cookies: String?) {
        session = cookies
    }

    @Volatile
    private var onRejected: () -> Unit = {}

    override fun watchSession(onRejected: () -> Unit) {
        this.onRejected = onRejected
    }

    /** Runs [block] with the account; a refused session is reported before the error goes on. */
    private inline fun <T> signed(block: () -> T): T = try {
        block()
    } catch (e: SessionExpired) {
        onRejected()
        throw e
    }

    override suspend fun profile(): AccountProfile = io { signed { account.profile() } }

    override suspend fun savedPlaylists(): Page<Collection> = io { signed { account.library(LIBRARY_PLAYLISTS) } }.onIo()

    override suspend fun savedAlbums(): Page<Collection> = io { signed { account.library(LIBRARY_ALBUMS) } }.onIo()

    override suspend fun followedArtists(): Page<Collection> = io { signed { account.library(LIBRARY_ARTISTS) } }.onIo()

    override fun canLike(song: Song): Boolean = song.uri.startsWith("$SCHEME://")

    override suspend fun setLiked(song: Song, liked: Boolean) {
        if (!canLike(song)) return
        io { signed { account.like(song.uri.removePrefix("$SCHEME://"), liked) } }
    }

    override suspend fun setDisliked(song: Song, disliked: Boolean) {
        if (!canLike(song)) return
        io { signed { account.dislike(song.uri.removePrefix("$SCHEME://"), disliked) } }
    }

    override suspend fun home(): Page<Shelf> = io { browsing { home() } }.onIo()

    override suspend fun explore(): ExploreFeed = io { browsing { explore() } }

    override suspend fun mood(mood: Mood): List<Shelf> = io { browsing { mood(mood) } }

    override suspend fun latestReleases(artists: List<String>): List<Release> = artists.flatMap { name ->
        // The artist is the first search result whose name is exactly this one.
        val artist = try {
            search(name, SearchKind.Artists).items
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            emptyList()
        }
            .firstNotNullOfOrNull { (it as? SearchResult.Group)?.collection?.takeIf { c -> c.title.trim().equals(name.trim(), ignoreCase = true) } }
        val channel = artist?.let(::channelId) ?: return@flatMap emptyList()
        try {
            io { browsing { artistReleases(channel) } }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            emptyList()
        }
    }

    /** Signed in, home, explore and moods come as the account sees them; otherwise anonymously. */
    private fun browsing(): YouTubeFeed = when (session != null) {
        true -> account
        false -> feed
    }

    /**
     * Runs [block] on [browsing]'s feed. When the account's session is refused it is reported, and
     * the same feed is read anonymously instead, since all of it is there without an account.
     */
    private inline fun <T> browsing(block: YouTubeFeed.() -> T): T = try {
        browsing().block()
    } catch (e: SessionExpired) {
        onRejected()
        feed.block()
    }

    override val scheme: String = SCHEME

    override fun knows(uri: String): Boolean = uri.startsWith("$SCHEME://")

    override fun loudnessDb(uri: String): Double? {
        if (!knows(uri)) return null
        return YouTubeLoudness.loudnessDb(uri.removePrefix("$SCHEME://"))
    }

    /**
     * YouTube Music's own lyrics, timed to the recording when it has them, or else plain text;
     * only for songs from YouTube.
     */
    override suspend fun lyrics(song: Song): Lyrics? {
        if (!song.uri.startsWith("$SCHEME://")) return null
        return io { feed.lyrics(song.uri.removePrefix("$SCHEME://")) }
    }

    override suspend fun chapters(song: Song): List<Chapter> {
        if (!song.uri.startsWith("$SCHEME://")) return emptyList()
        val id = LiveStreams.plain(song.uri).removePrefix("$SCHEME://")
        chaptersOf[id]?.let { return it }
        return io { keepChapters(id, StreamInfo.getInfo(service, "$WATCH_URL$id")) }
    }

    /** Keeps the chapters [info] marks for [id], at most [CHAPTERS_KEPT] videos' worth, and returns them. */
    private fun keepChapters(id: String, info: StreamInfo): List<Chapter> {
        val chapters = info.streamSegments.orEmpty()
            .map { Chapter(it.startTimeSeconds * 1000L, it.title.orEmpty().trim()) }
            .filter { it.title.isNotEmpty() }
            .sortedBy { it.startMs }
            .distinctBy { it.startMs }
            // One chapter is no split at all.
            .takeIf { it.size > 1 }
            .orEmpty()
        if (chaptersOf.size >= CHAPTERS_KEPT) chaptersOf.clear()
        chaptersOf[id] = chapters
        return chapters
    }

    override suspend fun matchSong(track: ForeignTrack): SongMatch? {
        val query = AlbumVersions.trackQuery(track) ?: return null
        val hits = search(query, SearchKind.Songs).items.asSequence()
            .mapNotNull { (it as? SearchResult.Track)?.song }
            .take(AlbumVersions.WEIGHED)
            .toList()
        var unsure: Song? = null
        for (song in hits) {
            when (AlbumVersions.matchTrack(track, song)) {
                true -> return SongMatch(song, sure = true)
                false -> unsure = unsure ?: song
                null -> Unit
            }
        }
        return unsure?.let { SongMatch(it, sure = false) }
    }

    override suspend fun search(query: String, kind: SearchKind): Page<SearchResult> = io {
        val filter = when (kind) {
            SearchKind.Songs -> YoutubeSearchQueryHandlerFactory.MUSIC_SONGS
            SearchKind.Videos -> YoutubeSearchQueryHandlerFactory.MUSIC_VIDEOS
            SearchKind.Albums -> YoutubeSearchQueryHandlerFactory.MUSIC_ALBUMS
            SearchKind.Artists -> YoutubeSearchQueryHandlerFactory.MUSIC_ARTISTS
            SearchKind.Playlists -> YoutubeSearchQueryHandlerFactory.MUSIC_PLAYLISTS
        }
        val extractor = service.getSearchExtractor(query, listOf(filter), "")
        extractor.fetchPage()
        page(extractor.initialPage, { io { extractor.getPage(it) } }) { item ->
            toResult(item)?.let { asKind(it, kind) }?.let { asLive(it, item, kind) }?.also { noteKind(it, kind) }
        }
    }

    /** A playlist found by a playlist search, which [toResult] would take for an album. */
    private fun asKind(result: SearchResult, kind: SearchKind): SearchResult = when {
        kind == SearchKind.Playlists && result is SearchResult.Group && result.collection.kind == CollectionKind.Album ->
            SearchResult.Group(result.collection.copy(kind = CollectionKind.Playlist))
        else -> result
    }

    /**
     * A live broadcast found by a video search, marked so and without a length. YouTube Music
     * marks it with a badge NewPipe does not read, and shows its view count where a length goes,
     * which NewPipe takes for one ("29M views" becomes 0:29). The one tell left is that no view
     * count is read: its place holds the channel name. A video with no views looks the same, and
     * a broadcast whose channel name holds a number does not; either still plays right.
     */
    private fun asLive(result: SearchResult, item: InfoItem, kind: SearchKind): SearchResult {
        if (kind != SearchKind.Videos) return result
        val track = result as? SearchResult.Track ?: return result
        if ((item as? StreamInfoItem)?.viewCount != 0L) return result
        return SearchResult.Track(track.song.copy(durationMs = 0, live = true))
    }

    /** Notes that a song search finds songs and a video search finds music videos. */
    private fun noteKind(result: SearchResult, kind: SearchKind) {
        val song = (result as? SearchResult.Track)?.song ?: return
        val id = song.uri.removePrefix("$SCHEME://")
        when (kind) {
            SearchKind.Songs -> kinds[id] = false
            SearchKind.Videos -> kinds[id] = true
            else -> Unit
        }
    }

    override fun hasVersions(song: Song): Boolean = knows(song.uri)

    /**
     * A music video's album version, from a signed-out song search for its title and artist, or
     * a song's music video, from a video search. Whether the track is a video comes from where
     * it was seen, or else from its watch page, which also gives a length a track lacks.
     */
    override suspend fun versions(song: Song): Versions? {
        if (!hasVersions(song)) return null
        paired[song.id]?.let { return it.versions }
        val id = song.uri.removePrefix("$SCHEME://")
        var track = song
        var isVideo = kinds[id]
        if (isVideo == null || track.durationMs <= 0) {
            io { feed.watched(id) }?.let { watched ->
                kinds[id] = watched.isVideo
                isVideo = watched.isVideo
                if (track.durationMs <= 0) track = track.copy(durationMs = watched.durationMs)
            }
        }
        val found = when (isVideo) {
            true -> AlbumVersions.songQuery(track)
                ?.let { query -> hits(query, SearchKind.Songs).firstOrNull { it.id != track.id && AlbumVersions.sameSong(track, it) } }
                ?.let { Versions(song = it, video = track) }
            false -> AlbumVersions.videoQuery(track)
                ?.let { query -> hits(query, SearchKind.Videos).firstOrNull { it.id != track.id && AlbumVersions.sameSong(it, track) } }
                ?.let { Versions(song = track, video = it) }
            null -> null
        }
        val answer = Paired(found)
        paired[song.id] = answer
        found?.let {
            paired[it.song.id] = answer
            paired[it.video.id] = answer
        }
        return found
    }

    /** The tracks among the first hits of a [kind] search for [query]. */
    private suspend fun hits(query: String, kind: SearchKind): List<Song> =
        search(query, kind).items.take(AlbumVersions.WEIGHED).mapNotNull { (it as? SearchResult.Track)?.song }

    /** A [versions] answer, kept with its misses, which a map of nulls could not hold. */
    private class Paired(val versions: Versions?)

    override suspend fun suggestions(query: String): List<String> = io {
        service.suggestionExtractor.suggestionList(query)
    }

    override suspend fun songs(collection: Collection): Page<Song> = io {
        // Signed in, playlists open as the account sees them, so private ones and liked songs work.
        if (session != null && collection.kind == CollectionKind.Playlist) {
            val list = collection.id.substringAfter("list=", "").substringBefore('&')
            if (list.isNotEmpty()) return@io account.playlistSongs(list).onIo()
        }
        when (collection.kind) {
            CollectionKind.Album, CollectionKind.Playlist -> {
                val info = PlaylistInfo.getInfo(service, collection.id)
                val first = page(
                    InfoItemsPage(info.relatedItems, info.nextPage, emptyList()),
                    { io { PlaylistInfo.getMoreItems(service, collection.id, it) } },
                    ::toSong,
                )
                // Search results never carry an album's length, but the album page itself does.
                Page(first.items, first.next, info.streamCount.takeIf { it >= 0 })
            }
            CollectionKind.Artist -> {
                // The artist's own Top songs list first; a song search for the name finds few for
                // a name that is a common word, as "Hujan" is.
                val own = channelId(collection)?.let { id ->
                    try {
                        browsing { artistSongs(id) }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        null
                    }
                }
                if (own != null) return@io own.onIo()
                val channel = runCatching { ChannelInfo.getInfo(service, collection.id) }.getOrNull()
                val tabs = channel?.tabs.orEmpty()
                // YouTube Music artist channels come back without tabs, so fall back to the
                // artist's songs from a song search.
                val tab = tabs.firstOrNull { ChannelTabs.VIDEOS in it.contentFilters }
                    ?: tabs.firstOrNull { ChannelTabs.TRACKS in it.contentFilters }
                    ?: return@io songsBy(collection.title)
                val info = ChannelTabInfo.getInfo(service, tab)
                page(
                    InfoItemsPage(info.relatedItems, info.nextPage, emptyList()),
                    { io { ChannelTabInfo.getMoreItems(service, tab, it) } },
                    { item -> (item as? StreamInfoItem)?.let(::toSong) },
                )
            }
        }
    }

    override suspend fun playlist(link: String): LinkedPlaylist? = io {
        val handlers = YoutubePlaylistLinkHandlerFactory.getInstance()
        // Links from the share sheet carry tracking (`si=`) and may point at a video in the list.
        val url = runCatching { handlers.fromUrl(link).url }.getOrNull() ?: return@io null
        // Signed in, read it as the account sees it, so the user's own private playlists import too.
        if (session != null) {
            val list = url.substringAfter("list=", "").substringBefore('&')
            account.playlist(list)?.let { (title, songs) ->
                // The account's answer does not always name the list; a public one is named on its own page.
                val name = title?.takeIf { it.isNotBlank() }
                    ?: runCatching { PlaylistInfo.getInfo(service, url).name }.getOrNull().orEmpty()
                val collection = Collection(playlistId(url), CollectionKind.Playlist, name, null, songs.items.firstOrNull()?.artworkUri)
                return@io LinkedPlaylist(collection, songs.onIo())
            }
        }
        val info = try {
            PlaylistInfo.getInfo(service, url)
        } catch (e: ContentNotAvailableException) {
            throw ContentUnavailable("youtube: playlist unavailable", e)
        }
        val first = page(
            InfoItemsPage(info.relatedItems, info.nextPage, emptyList()),
            { io { PlaylistInfo.getMoreItems(service, url, it) } },
            ::toSong,
        )
        val collection = Collection(
            id = playlistId(url),
            kind = CollectionKind.Playlist,
            title = info.name,
            subtitle = info.uploaderName?.takeIf { it.isNotBlank() },
            artworkUri = artwork(info.thumbnails),
            count = info.streamCount.takeIf { it >= 0 },
        )
        LinkedPlaylist(collection, Page(first.items, first.next, collection.count))
    }

    override suspend fun song(link: String): Song? = io {
        // The handler reads music.youtube.com, www and m.youtube.com and youtu.be, and drops `si=` and the like.
        val id = runCatching { YoutubeStreamLinkHandlerFactory.getInstance().getId(link) }.getOrNull()
            ?: return@io null
        val extractor = service.getStreamExtractor("$WATCH_URL$id")
        try {
            extractor.fetchPage()
        } catch (e: ContentNotAvailableException) {
            throw ContentUnavailable("youtube: song unavailable", e)
        }
        Song(
            id = "yt:$id",
            title = extractor.name,
            artist = extractor.uploaderName.removeSuffix(" - Topic").takeIf { it.isNotBlank() },
            album = null,
            durationMs = extractor.length.takeIf { it > 0 }?.times(1000) ?: 0,
            uri = "$SCHEME://$id",
            artworkUri = artwork(extractor.thumbnails),
        )
    }

    override suspend fun trending(): Chart = io {
        // YouTube Charts (charts.youtube.com) now wants a reCAPTCHA token with every request, so the
        // chart comes from YouTube Music's own charts page, which the anonymous client can read.
        val country = NewPipe.getPreferredContentCountry().countryCode
        val songs = feed.trending()?.takeIf { it.isNotEmpty() } ?: error("youtube: the charts page has no chart")
        Chart(country, Page(songs, null))
    }

    override fun hasRadio(song: Song): Boolean = song.uri.startsWith("$SCHEME://")

    override fun isMix(collection: Collection): Boolean = mixId(collection) != null

    override suspend fun mix(collection: Collection): Page<Song> = io {
        browsing().mix(mixId(collection) ?: error("youtube: not a mix"))
    }.onIo()

    /**
     * The list id of a mix: YouTube's generated playlists start with RD, except the curated
     * RDCLAK ones, which are ordinary playlists that end.
     */
    private fun mixId(collection: Collection): String? = collection.id
        .takeIf { collection.kind == CollectionKind.Playlist }
        ?.substringAfter("list=", "")?.substringBefore('&')
        ?.takeIf { it.startsWith("RD") && !it.startsWith("RDCLAK") }

    override fun songLink(song: Song): String? = song.uri.takeIf { it.startsWith("$SCHEME://") }
        ?.let { "$MUSIC_ORIGIN/watch?v=" + it.removePrefix("$SCHEME://") }

    override fun hasArtistRadio(collection: Collection): Boolean = channelId(collection) != null

    override suspend fun artistRadio(collection: Collection): Page<Song> = io {
        val feed = browsing()
        val id = feed.artistRadioId(channelId(collection) ?: error("youtube: not an artist"))
            ?: throw ContentUnavailable("youtube: the artist has no radio")
        feed.mix(id)
    }.onIo()

    /** The channel id of an artist collection, which is a channel URL. */
    private fun channelId(collection: Collection): String? = collection.id
        .takeIf { collection.kind == CollectionKind.Artist }
        ?.substringAfter("/channel/", "")?.substringBefore('/')?.substringBefore('?')
        ?.takeIf { it.startsWith("UC") }

    /**
     * YouTube Music's own radio for [song], the mix RDAMVM plus its video id, queued as the app
     * queues it: more varied than YouTube's mix of the same id, which leans on the one artist.
     * Signed in, it follows the account's taste.
     */
    override suspend fun radio(song: Song): Page<Song> = io {
        browsing().mix("RDAMVM" + song.uri.removePrefix("$SCHEME://")).without(song.id)
    }.onIo()

    /** This page and the ones after it, without the song [id]. */
    private fun Page<Song>.without(id: String): Page<Song> =
        Page(items.filter { it.id != id }, next?.let { fetch -> suspend { fetch().without(id) } })

    /**
     * Blocks on the network: called by the player's loading thread as a song opens, never from the
     * main thread or a coroutine on it.
     */
    override fun resolve(uri: String): ResolvedStream = resolveIn(uri, quality(LiveStreams.plain(uri)))

    override fun resolveForDownload(uri: String): ResolvedStream = resolveIn(uri, downloadQuality())

    /**
     * The stream of [uri] in quality [wanted], from the cache while its URL is still good. A live
     * broadcast has no file: under its live URI ([LiveStreams]) it resolves to its HLS playlist,
     * and under its plain URI it throws [LiveStreamException] so the player opens it as live.
     */
    private fun resolveIn(uri: String, wanted: AudioQuality): ResolvedStream {
        val live = LiveStreams.isLive(uri)
        val id = LiveStreams.plain(uri).removePrefix("$SCHEME://")
        val liveKey = "$id@live"
        val now = System.currentTimeMillis()
        resolved[liveKey]?.takeIf { it.expiresAt > now }?.let {
            if (live) return it.stream
            throw LiveStreamException(uri)
        }
        val key = "$id@$wanted"
        if (!live) resolved[key]?.takeIf { it.expiresAt > now }?.let { return it.stream }

        return fromEither(uri, id, wanted, now)
    }

    /**
     * Asks for the streams NewPipe's way and, when that fails for no fault of the song or the
     * connection, once as the other client ([YouTubeOtherClient]). A broadcast under its live URI
     * is NewPipe's alone. Throws [StreamsRefusedException] when YouTube turns this network away.
     */
    private fun fromEither(uri: String, id: String, wanted: AudioQuality, now: Long): ResolvedStream {
        try {
            return fromNewPipe(uri, id, wanted, now)
        } catch (e: Exception) {
            if (!worthAnotherWay(e)) throw e
            if (blamesVisitor(e)) http.forgetVisitor(http.visitor)
            var other: Exception? = null
            if (!LiveStreams.isLive(uri)) {
                try {
                    return fromOtherClient(id, wanted, now)
                } catch (second: Exception) {
                    other = second
                }
            }
            if (isRefusal(e) || other is YouTubeOtherClient.Refused) {
                val otherReason = when (val o = other) {
                    null -> "not asked"
                    is YouTubeOtherClient.Refused -> o.reason
                    else -> o.javaClass.simpleName
                }
                val message = "youtube: refusing this network (NewPipe: ${e.javaClass.simpleName}; other client: $otherReason)"
                throw StreamsRefusedException(message, e).also { thrown -> other?.let(thrown::addSuppressed) }
            }
            other?.let(e::addSuppressed)
            throw e
        }
    }

    /** Whether [e] says YouTube turns this network or visitor away for now. */
    private fun isRefusal(e: Exception): Boolean =
        generateSequence<Throwable>(e) { it.cause }.any { it is SignInConfirmNotBotException || it is ReCaptchaException }

    /**
     * Whether another way of asking may get past [e]: not when it is about the song itself, nor
     * when the connection failed, which NewPipe may wrap in an error of its own.
     */
    private fun worthAnotherWay(e: Exception): Boolean = when (e) {
        is LiveStreamException, is LiveStreamEndedException,
        is AgeRestrictedContentException, is PrivateContentException, is PaidContentException,
        is YoutubeMusicPremiumContentException, is GeographicRestrictionException, is AccountTerminatedException,
        -> false
        else -> generateSequence<Throwable>(e) { it.cause }.none { it is IOException }
    }

    /**
     * Whether [e], from opening a song's streams, may be the fault of the anonymous visitor. Not
     * for the bot check: it falls on requests at random, on a new visitor as often as on this one,
     * and this one may be a good one, not cut off after the first megabyte.
     */
    private fun blamesVisitor(e: Exception): Boolean =
        worthAnotherWay(e) && generateSequence<Throwable>(e) { it.cause }.none { it is SignInConfirmNotBotException }

    /** Asks YouTube for the streams of video [id] through NewPipe and keeps the one [resolveIn] wants. */
    private fun fromNewPipe(uri: String, id: String, wanted: AudioQuality, now: Long): ResolvedStream {
        val live = LiveStreams.isLive(uri)
        val liveKey = "$id@live"
        val info = service.getStreamExtractor("$WATCH_URL$id")
        http.streamsOnly { info.fetchPage() }
        val visitor = http.visitor
        if (info.streamType == StreamType.LIVE_STREAM) {
            // Only the Apple client's playlist keeps the sound apart from the picture.
            val playlist = info.hlsUrl.takeIf { it.isNotEmpty() } ?: error("youtube: no live stream for $id")
            resolved[liveKey] = Cached(ResolvedStream(playlist, headersFor(playlist)), now + LIVE_TTL_MS, visitor)
            if (live) return resolved.getValue(liveKey).stream
            throw LiveStreamException(uri)
        }
        if (live) throw LiveStreamEndedException(uri)
        val streams = info.audioStreams.filter { it.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP && it.isUrl }
        val audio = choose("$id@$wanted", streams, wanted, { it.itag }, { it.averageBitrate }, { it.format == MediaFormat.M4A })
            ?: error("youtube: no playable audio stream for $id")

        return keep("$id@$wanted", ResolvedStream(audio.content, headersFor(audio.content)), now, visitor)
    }

    /** Like [fromNewPipe], as the other client. It gives no broadcasts and knows no visitor to keep. */
    private fun fromOtherClient(id: String, wanted: AudioQuality, now: Long): ResolvedStream {
        val streams = YouTubeOtherClient.audio(id, country)
        val audio = choose("$id@$wanted", streams, wanted, { it.itag }, { it.bitrate }, { it.mp4 })
            ?: error("youtube: the other client gave no audio")
        val headers = mapOf("User-Agent" to YouTubeOtherClient.USER_AGENT)
        return keep("$id@$wanted", ResolvedStream(audio.url, headers), now, visitor = null)
    }

    /**
     * The one of [streams] to play under [key] in quality [wanted]: the itag given out before when
     * it is offered ([itags]), otherwise the best for the quality. Null when there is none.
     */
    private fun <T> choose(
        key: String,
        streams: List<T>,
        wanted: AudioQuality,
        itag: (T) -> Int,
        bitrate: (T) -> Int,
        mp4: (T) -> Boolean,
    ): T? {
        val before = itags[key]
        val chosen = streams.firstOrNull { itag(it) == before } ?: when (wanted) {
            AudioQuality.High -> streams.maxByOrNull(bitrate)
            AudioQuality.Normal -> streams.maxWithOrNull(compareBy<T> { mp4(it) }.thenBy { bitrate(it) })
            AudioQuality.DataSaver -> streams.minByOrNull { bitrate(it).takeIf { b -> b > 0 } ?: Int.MAX_VALUE }
        }
        if (chosen != null) itags[key] = itag(chosen)
        return chosen
    }

    /** Caches [stream] under [key] and hands it back. */
    private fun keep(key: String, stream: ResolvedStream, now: Long, visitor: Any?): ResolvedStream {
        // Expired addresses go as new ones come, so the map holds only the songs of the last hours.
        resolved.values.removeIf { it.expiresAt <= now }
        resolved[key] = Cached(stream, now + STREAM_TTL_MS, visitor)
        return stream
    }

    /** A stream, how long its URL is good for, and the visitor it was given to. */
    private class Cached(val stream: ResolvedStream, val expiresAt: Long, val visitor: Any?)

    private companion object {
        const val SCHEME = "hihu-yt"
        const val MUSIC_ORIGIN = "https://music.youtube.com"
        const val SIGN_IN_URL = "https://accounts.google.com/ServiceLogin?service=youtube&continue=https%3A%2F%2Fmusic.youtube.com%2F"
        const val LIBRARY_PLAYLISTS = "FEmusic_liked_playlists"
        const val LIBRARY_ALBUMS = "FEmusic_liked_albums"
        const val LIBRARY_ARTISTS = "FEmusic_library_corpus_artists"
        const val WATCH_URL = "https://www.youtube.com/watch?v="
        const val YOUTUBE_ORIGIN = "https://www.youtube.com"
        const val FALLBACK_COUNTRY = "US"
        // Stream URLs are valid for about six hours; refresh well before that.
        const val STREAM_TTL_MS = 3L * 60 * 60 * 1000
        // A live playlist is asked for again when the player falls out of it; keep it short.
        const val LIVE_TTL_MS = 30L * 60 * 1000
        /** How many pages in a row may come out empty after filtering before a list is taken to end. */
        const val SKIPPED_PAGES = 3
        /** How many videos' chapters are kept in memory before they are all let go. */
        const val CHAPTERS_KEPT = 50
        /** How many songs' itags are remembered, far more than a queue plays in a sitting. */
        const val ITAGS_KEPT = 1000
    }

    /**
     * Wraps a NewPipe page, keeping what [map] accepts. The page after it is fetched with [fetch],
     * which closes over the extractor or URL the first page came from.
     */
    private fun <I : InfoItem, T> page(
        page: InfoItemsPage<I>,
        fetch: suspend (NewPipePage) -> InfoItemsPage<I>,
        map: (I) -> T?,
    ): Page<T> {
        val next = page.nextPage?.takeIf { NewPipePage.isValid(it) }
        return Page(page.items.mapNotNull(map), next?.let { { page(fetch(it), fetch, map) } })
    }

    /** Songs credited to [artist], from a song search for the name; other artists are dropped. */
    private suspend fun songsBy(artist: String): Page<Song> {
        val extractor = service.getSearchExtractor(artist, listOf(YoutubeSearchQueryHandlerFactory.MUSIC_SONGS), "")
        extractor.fetchPage()
        val name = artist.lowercase(Locale.ROOT)
        return page(extractor.initialPage, { io { extractor.getPage(it) } }) { item ->
            (item as? StreamInfoItem)?.let(::toSong)?.takeIf { credits(it.artist.orEmpty().lowercase(Locale.ROOT), name) }
        }.skippingEmpty()
    }

    /**
     * This page, or when all its rows were dropped, the next one that keeps some, at most
     * [SKIPPED_PAGES] further on. A pager takes a page with nothing new for the end of the list.
     */
    private suspend fun <T> Page<T>.skippingEmpty(tries: Int = SKIPPED_PAGES): Page<T> {
        val fetch = next
        if (items.isEmpty() && fetch != null && tries > 0) return fetch().skippingEmpty(tries - 1)
        return Page(items, fetch?.let { { it().skippingEmpty() } }, total)
    }

    /**
     * Whether [name] is one of the names credited in [artists], as in "Queen & David Bowie", or
     * the whole of one, as in "Simon & Garfunkel"; not a part of another name, as in "Gigi
     * Finizio" or "Queens of the Stone Age".
     */
    private fun credits(artists: String, name: String): Boolean =
        artists.split(", ", " feat. ", " ft. ", " x ").any { part ->
            val credit = part.trim()
            credit == name || credit.split(" & ").any { it.trim() == name }
        }

    /**
     * The id of the playlist at [url], in the form Home and Explore give it, so a playlist found
     * by a search or a pasted link is the same one as on Home, not a second.
     */
    private fun playlistId(url: String): String {
        val list = url.substringAfter("list=", "").substringBefore('&')
        return when (list.isEmpty()) {
            true -> url
            false -> "$MUSIC_ORIGIN/playlist?list=$list"
        }
    }

    private fun toResult(item: InfoItem): SearchResult? = when (item) {
        is StreamInfoItem -> toSong(item)?.let(SearchResult::Track)
        is PlaylistInfoItem -> SearchResult.Group(
            Collection(
                id = playlistId(item.url),
                kind = CollectionKind.Album,
                title = item.name,
                subtitle = item.uploaderName?.takeIf { it.isNotBlank() },
                artworkUri = artwork(item.thumbnails),
                count = item.streamCount.takeIf { it >= 0 },
            ),
        )
        is ChannelInfoItem -> SearchResult.Group(
            Collection(
                id = item.url,
                kind = CollectionKind.Artist,
                title = item.name,
                subtitle = null,
                artworkUri = artwork(item.thumbnails),
                count = item.subscriberCount.takeIf { it >= 0 },
            ),
        )
        else -> null
    }

    private fun toSong(item: StreamInfoItem): Song? {
        val id = runCatching { YoutubeStreamLinkHandlerFactory.getInstance().getId(item.url) }.getOrNull() ?: return null
        return Song(
            id = "yt:$id",
            title = item.name,
            artist = item.uploaderName?.removeSuffix(" - Topic")?.takeIf { it.isNotBlank() },
            album = null,
            durationMs = item.duration.takeIf { it > 0 }?.times(1000) ?: 0,
            uri = "$SCHEME://$id",
            artworkUri = artwork(item.thumbnails),
        )
    }

    /** The largest thumbnail, asked for at a size that suits the full player. */
    private fun artwork(images: List<Image>): String? =
        images.maxByOrNull { it.height * it.width }?.url?.let(::atArtworkSize)

    /** Forgets the stream URLs kept for [uri], so the next open resolves it afresh. */
    override fun invalidate(uri: String) {
        val prefix = LiveStreams.plain(uri).removePrefix("$SCHEME://") + "@"
        resolved.entries.removeIf { (key, cached) ->
            key.startsWith(prefix).also { if (it) http.forgetVisitor(cached.visitor) }
        }
    }

    /** YouTube ties a stream URL to the IP address that asked for it, so a new network needs new ones. */
    override fun invalidateAll() {
        resolved.clear()
        http.forgetVisitor(http.visitor)
    }

    /** The headers a stream URL expects, which depend on the YouTube client it was issued to. */
    private fun headersFor(url: String): Map<String, String> = when {
        YoutubeParsingHelper.isVisionOsStreamingUrl(url) ->
            mapOf("User-Agent" to YoutubeParsingHelper.getVisionOsUserAgent(null))
        YoutubeParsingHelper.isWebStreamingUrl(url) -> mapOf(
            "User-Agent" to HttpDownloader.USER_AGENT,
            "Origin" to YOUTUBE_ORIGIN,
            "Referer" to "$YOUTUBE_ORIGIN/",
        )
        else -> mapOf("User-Agent" to HttpDownloader.USER_AGENT)
    }
}

/** Makes every later page of [this] fetch on the IO dispatcher too, not just the first. */
private fun <T> Page<T>.onIo(): Page<T> = Page(items, next?.let { fetch -> suspend { io { fetch() }.onIo() } }, total)

/** NewPipe blocks on the network, so every call goes through here. */
private suspend fun <T> io(block: suspend () -> T): T = withContext(Dispatchers.IO) { block() }

/** The size part of a googleusercontent image URL, as in `=w120-h120`. */
private val SIZE_WH = Regex("=w\\d+-h\\d+")

/** The size part of an avatar URL, as in `=s88`. */
private val SIZE_S = Regex("=s\\d+")

/** The size covers and avatars are asked for at, enough for the full player. */
private const val ARTWORK_SIZE = 544

/** [url], a googleusercontent image, asked for at [ARTWORK_SIZE] whichever way it names its size. */
internal fun atArtworkSize(url: String): String = url
    .replace(SIZE_WH, "=w$ARTWORK_SIZE-h$ARTWORK_SIZE")
    .replace(SIZE_S, "=s$ARTWORK_SIZE")
