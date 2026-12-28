package app.hihu

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.NoOpCacheEvictor
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.ContentMetadata
import androidx.media3.datasource.cache.ContentMetadataMutations
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import androidx.media3.common.C
import app.hihu.music.LiveStreams
import java.util.concurrent.ConcurrentHashMap
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.exoplayer.offline.Download
import androidx.media3.exoplayer.offline.DownloadManager
import androidx.media3.exoplayer.offline.DownloadRequest
import androidx.media3.exoplayer.offline.DownloadService
import app.hihu.state.Log
import app.hihu.music.LiveStreamException
import app.hihu.music.Song
import app.hihu.music.ResolvedStream
import app.hihu.music.StreamResolver
import app.hihu.state.KeptStreams
import app.hihu.state.DownloadEngine
import app.hihu.state.DownloadProgress
import app.hihu.state.DownloadStatus
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.util.concurrent.Executors

/**
 * Downloads on Media3's DownloadManager, into a cache in the app's own storage that nothing else
 * can read and that goes with the app when it is uninstalled. The player reads through the same
 * cache, so a downloaded song plays with no network. One instance per process: a cache folder
 * can only be opened once.
 */
@OptIn(UnstableApi::class)
class Offline(
    private val context: Context,
    resolvers: List<StreamResolver>,
    /** Told the URI of each song as its download starts, so its loudness is known offline. */
    private val onDownload: (String) -> Unit = {},
    /** Whether songs streamed lately are kept, read each time a song opens. */
    private val keepStreamed: () -> Boolean = { false },
    /** The quality the song with this URI streams in now, so a song kept in one is not played for another. */
    private val quality: (uri: String) -> String = { "" },
) : DownloadEngine, KeptStreams {
    private val schemes = resolvers.associateBy { it.scheme }
    private val database = StandaloneDatabaseProvider(context)
    private val cache = SimpleCache(File(context.filesDir, FOLDER), NoOpCacheEvictor(), database)

    /**
     * The songs streamed lately, kept up to [STREAMED_BYTES] with the least recently played let go
     * first. Apart from the downloads, which are never let go on their own.
     */
    private val streamed = SimpleCache(File(context.filesDir, STREAMED_FOLDER), LeastRecentlyUsedCacheEvictor(STREAMED_BYTES), database)

    /** The kept songs opened in this run. One kept in part from an earlier run is fetched again whole. */
    private val openedThisRun: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /** The songs whose kept copies and stream are to be let go at their next open ([fetchAnew]). */
    private val toFetchAnew: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /** Downloaded songs that would not play, streamed instead while online, for the rest of the run. */
    private val distrusted: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /** What the player streams from, in the streaming quality. */
    private val upstream: DataSource.Factory = upstream { resolver, uri -> resolver.resolve(uri) }

    /** What downloads read from, in the download quality. */
    private val downloadUpstream: DataSource.Factory = upstream { resolver, uri -> resolver.resolveForDownload(uri) }

    /**
     * Local files and plain URLs open as they are. A provider URI such as `hihu-yt://<id>` is
     * resolved to its stream URL and headers by [resolve] on the loading thread, every time it is
     * opened.
     */
    private fun upstream(resolve: (StreamResolver, String) -> ResolvedStream): DataSource.Factory {
        val http = DefaultHttpDataSource.Factory().setAllowCrossProtocolRedirects(true)
        // YouTube streams are read in chunks; YouTube slows a request for the whole file.
        val resolving = ResolvingDataSource.Factory(DefaultDataSource.Factory(context, ChunkedStreamDataSource.Factory(http))) { spec ->
            val resolver = schemes[spec.uri.scheme] ?: return@Factory spec
            val stream = resolve(resolver, spec.uri.toString())
            spec.withUri(Uri.parse(stream.url)).withAdditionalHeaders(stream.headers)
        }
        // A URL YouTube stops accepting mid-song is fetched again on the player's retry.
        return RefreshingDataSource.Factory(resolving) { uri -> schemes[uri.scheme]?.invalidate(uri.toString()) }
    }

    /**
     * What the player reads through: a downloaded song from the cache, without resolving or any
     * network; a song streamed lately from where it was kept; anything else from its source.
     */
    val playerSource: DataSource.Factory = DataSource.Factory { PlayerDataSource() }

    /** Reads a song from [cache] when its download is whole. */
    private val fromDownloads = CacheDataSource.Factory()
        .setCache(cache)
        .setUpstreamDataSourceFactory { KeepingDataSource() }
        .setCacheWriteDataSinkFactory(null)
        .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)

    /**
     * Picks per open where a song is read from. A download still under way is not read from
     * [cache]: its first part is in the download quality and the rest would come from the stream,
     * which need not line up byte for byte.
     */
    private inner class PlayerDataSource : DataSource {
        private val downloaded = fromDownloads.createDataSource()
        private val other = KeepingDataSource()
        private var opened: DataSource? = null

        override fun addTransferListener(transferListener: TransferListener) {
            downloaded.addTransferListener(transferListener)
            other.addTransferListener(transferListener)
        }

        override fun open(dataSpec: DataSpec): Long {
            val key = dataSpec.key ?: dataSpec.uri.toString()
            // Here, on the loading thread, once the load that failed is over and writes no more.
            if (toFetchAnew.remove(key)) letGo(key)
            val source = when (isDownloaded(key) && !(online && key in distrusted)) {
                true -> downloaded
                false -> other
            }
            opened = source
            return source.open(dataSpec)
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
            checkNotNull(opened).read(buffer, offset, length)

        override fun getUri(): Uri? = opened?.uri

        override fun getResponseHeaders(): Map<String, List<String>> = opened?.responseHeaders ?: emptyMap()

        override fun close() {
            val source = opened ?: return
            opened = null
            source.close()
        }
    }

    /** Whether the song stored under [key] is in [cache] whole, read from the cache itself so it holds before the index is. */
    private fun isDownloaded(key: String): Boolean {
        val length = ContentMetadata.getContentLength(cache.getContentMetadata(key))
        return length != C.LENGTH_UNSET.toLong() && cache.isCached(key, 0, length)
    }

    /**
     * Has the song at [uri] read from its source again at its next open, after what was read of
     * it would not play: its copies kept from streaming and its stream URL are let go then, and a
     * download of it is passed by, not deleted, while online. False when there is no source to
     * fetch it from: not a provider's song, or a downloaded one while offline. On the main thread.
     */
    fun fetchAnew(uri: String): Boolean {
        if (Uri.parse(uri).scheme !in schemes) return false
        if (isDownloaded(uri)) {
            if (!online) return false
            distrusted += uri
        }
        toFetchAnew += uri
        return true
    }

    /** Lets go of the stream URL of [uri] and of every copy of it kept from streaming. */
    private fun letGo(uri: String) {
        schemes[Uri.parse(uri).scheme]?.invalidate(uri)
        streamed.keys.filter { it.startsWith("$uri@") }.forEach { key ->
            streamed.removeResource(key)
            // Still listed when something writes to it, or it has a length and no data: the old
            // length must not be read for the new stream.
            if (key in streamed.keys) {
                val forgetLength = ContentMetadataMutations().remove(ContentMetadata.KEY_CONTENT_LENGTH)
                runCatching { streamed.applyContentMetadataMutations(key, forgetLength) }
            }
        }
    }

    /**
     * Streams a provider song through [streamed], so it is kept as it plays and read from there
     * next time; anything else, a broadcast, or every song while keeping is off, goes straight
     * to its source.
     */
    private inner class KeepingDataSource : DataSource {
        private val plain = upstream.createDataSource()
        private val keeping = CacheDataSource.Factory()
            .setCache(streamed)
            .setUpstreamDataSourceFactory(upstream)
            .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
            .createDataSource()
        private var opened: DataSource? = null

        override fun addTransferListener(transferListener: TransferListener) {
            plain.addTransferListener(transferListener)
            keeping.addTransferListener(transferListener)
        }

        override fun open(dataSpec: DataSpec): Long {
            val key = keptKey(dataSpec)
            val source = when (key) {
                null -> plain
                else -> keeping
            }
            opened = source
            return source.open(key?.let { dataSpec.buildUpon().setKey(it).build() } ?: dataSpec)
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
            checkNotNull(opened).read(buffer, offset, length)

        override fun getUri(): Uri? = opened?.uri

        override fun getResponseHeaders(): Map<String, List<String>> = opened?.responseHeaders ?: emptyMap()

        override fun close() {
            val source = opened ?: return
            opened = null
            source.close()
        }
    }

    /**
     * The key [spec]'s song is kept under, which names its quality too, since a stream in one
     * quality and one in another do not line up byte for byte; null when it is not to be kept.
     * Read on the loading thread.
     */
    private fun keptKey(spec: DataSpec): String? {
        if (!keepStreamed()) return null
        val uri = spec.uri.toString()
        if (spec.uri.scheme !in schemes || LiveStreams.isLive(uri)) return null
        val key = "$uri@${quality(uri)}"
        if (isWhole(key)) return key
        // Offline, a song kept whole in another quality plays from there rather than failing.
        if (!online) streamed.keys.firstOrNull { it.startsWith("$uri@") && isWhole(it) }?.let { return it }
        // A stream URL is fetched anew each run and may not be the very file kept last time.
        if (openedThisRun.add(key)) streamed.removeResource(key)
        return key
    }

    private fun isWhole(key: String): Boolean {
        val length = ContentMetadata.getContentLength(streamed.getContentMetadata(key))
        return length != C.LENGTH_UNSET.toLong() && streamed.isCached(key, 0, length)
    }

    /**
     * The URIs of the songs kept whole from streaming, in any quality, so they play with no
     * network. Blocks, so not on the main thread.
     */
    override fun keptUris(): Set<String> =
        streamed.keys.filter(::isWhole).mapTo(HashSet()) { it.substringBeforeLast('@') }

    /** Lets go of every song kept from streaming. Blocks, so not on the main thread. */
    fun forgetStreamed() {
        streamed.keys.toList().forEach(streamed::removeResource)
        openedThisRun.clear()
    }

    val manager = DownloadManager(
        context,
        database,
        cache,
        CacheDataSource.Factory().setCache(cache).setUpstreamDataSourceFactory(downloadUpstream),
        Executors.newFixedThreadPool(PARALLEL),
    ).apply {
        maxParallelDownloads = PARALLEL
        addListener(object : DownloadManager.Listener {
            override fun onInitialized(downloadManager: DownloadManager) = readIndex()
            override fun onDownloadChanged(downloadManager: DownloadManager, download: Download, finalException: Exception?) {
                val id = download.request.id
                if (generateSequence<Throwable>(finalException) { it.cause }.any { it is LiveStreamException }) {
                    Log.i(TAG, "downloads: a song is a live broadcast, not downloading it")
                    _live.value += id
                    remove(id)
                }
                when (val progress = download.toProgress()) {
                    null -> known.remove(download.request.id)
                    else -> known[download.request.id] = progress
                }
                refresh()
            }
            override fun onDownloadRemoved(downloadManager: DownloadManager, download: Download) {
                known.remove(download.request.id)
                refresh()
            }
        })
    }

    private val _live = MutableStateFlow<Set<String>>(emptySet())
    override val live: StateFlow<Set<String>> = _live.asStateFlow()

    private val _progress = MutableStateFlow<Map<String, DownloadProgress>>(emptyMap())
    override val progress: StateFlow<Map<String, DownloadProgress>> = _progress.asStateFlow()

    /** Every download's last known state, read from the index once and then kept from the listener. */
    private val known = HashMap<String, DownloadProgress>()

    // DownloadManager reports changes of state, not of percentage, so progress is read on a timer
    // while something downloads, from the running downloads in memory.
    private val main = Handler(Looper.getMainLooper())
    private val tick = Runnable { refresh() }

    private val _loaded = MutableStateFlow(false)
    override val loaded: StateFlow<Boolean> = _loaded.asStateFlow()

    /** Whether one of Hihu's screens is showing; only then may the download service be started. */
    private var visible = false

    /** Downloads asked for while no screen showed, like a heart's from a Wi-Fi callback; sent once one does. */
    private val waiting = ArrayList<DownloadRequest>()

    /** Downloads removed while no screen showed; removed once one does. */
    private val removals = ArrayList<String>()

    override fun supports(song: Song): Boolean = Uri.parse(song.uri).scheme in schemes && song.id !in _live.value

    override fun start(song: Song, wifiOnly: Boolean) {
        val request = DownloadRequest.Builder(song.id, Uri.parse(song.uri))
            // The player looks songs up by their URI, so the download is stored under it too.
            .setCustomCacheKey(song.uri)
            // Kept in the download's own record, so the rule outlives the process.
            .setData(if (wifiOnly) WIFI_ONLY else ByteArray(0))
            .build()
        onDownload(song.uri)
        main.post {
            when (visible) {
                true -> send(request)
                false -> waiting += request
            }
        }
    }

    override fun remove(songId: String) {
        main.post {
            waiting.removeAll { it.id == songId }
            when (visible) {
                true -> DownloadService.sendRemoveDownload(context, HihuDownloadService::class.java, songId, false)
                false -> removals += songId
            }
        }
    }

    /**
     * Told on the main thread when a screen of Hihu starts or the last one stops. Android lets an
     * app start its download service only while it is in front, so what was asked for in the
     * background is sent now, and downloads left waiting from before go on.
     */
    fun setVisible(now: Boolean) {
        val became = now && !visible
        visible = now
        if (!became) return
        removals.forEach { DownloadService.sendRemoveDownload(context, HihuDownloadService::class.java, it, false) }
        removals.clear()
        waiting.forEach(::send)
        waiting.clear()
        resumeUnfinished()
    }

    /** The download manager starts paused until its service runs; unfinished downloads go on here. */
    private fun resumeUnfinished() {
        if (!visible || !_loaded.value) return
        if (known.values.any { it.status == DownloadStatus.Queued || it.status == DownloadStatus.Downloading }) {
            DownloadService.sendResumeDownloads(context, HihuDownloadService::class.java, false)
        }
    }

    private fun send(request: DownloadRequest) =
        DownloadService.sendAddDownload(context, HihuDownloadService::class.java, request, stopReasonFor(request), false)

    /** Whether the network in use costs per byte, as last told by the system; true until it says. */
    private var metered = true

    /** Whether the phone can reach the internet now, as last told by the system. Read on the loading thread. */
    @Volatile
    private var online = true

    /** The network in use, as last told by the system, to see when the phone moves to another one. */
    private var defaultNetwork: Network? = null

    private fun stopReasonFor(request: DownloadRequest): Int = when (request.data.contentEquals(WIFI_ONLY) && metered) {
        true -> STOP_ON_MOBILE
        false -> Download.STOP_REASON_NONE
    }

    /**
     * Stops the Wi-Fi-only downloads while the network costs per byte and lets them go on when it
     * does not. Downloads asked for any other way are left alone. On the main thread.
     */
    private fun applyNetwork() {
        if (!_loaded.value) return
        manager.currentDownloads.forEach { download ->
            val wanted = stopReasonFor(download.request)
            if (download.stopReason != wanted && download.stopReason in setOf(Download.STOP_REASON_NONE, STOP_ON_MOBILE)) {
                manager.setStopReason(download.request.id, wanted)
            }
        }
    }

    init {
        val connectivity = context.getSystemService(ConnectivityManager::class.java)
        // With no network at all the callback says nothing, so it starts from what is there now.
        online = connectivity.getNetworkCapabilities(connectivity.activeNetwork)
            ?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true
        connectivity.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
                // Another network, like Wi-Fi to mobile data, means another IP address, which the
                // stream URLs kept so far no longer work from.
                if (defaultNetwork != null && defaultNetwork != network) schemes.values.forEach { it.invalidateAll() }
                defaultNetwork = network
                metered = !capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
                online = capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
                applyNetwork()
            }

            override fun onLost(network: Network) {
                metered = true
                online = false
                applyNetwork()
            }
        }, main)
    }

    override fun bytesUsed(): Long = cache.cacheSpace

    /**
     * Whether [item] comes over the network as it plays: a provider song that is not downloaded.
     * Read on the main thread, where the download listener keeps [known].
     */
    fun streams(item: MediaItem): Boolean {
        val uri = item.localConfiguration?.uri ?: item.requestMetadata.mediaUri ?: return false
        return uri.scheme in schemes && known[item.mediaId]?.status != DownloadStatus.Done
    }

    /** Reads the stored downloads once, when the manager is ready. */
    private fun readIndex() {
        manager.downloadIndex.getDownloads().use { cursor ->
            while (cursor.moveToNext()) cursor.download.toProgress()?.let { known[cursor.download.request.id] = it }
        }
        refresh()
        _loaded.value = true
        applyNetwork()
        resumeUnfinished()
    }

    /** Publishes every download's state into [progress], and keeps doing so while one is downloading. */
    private fun refresh() {
        val all = HashMap(known)
        manager.currentDownloads.forEach { download -> download.toProgress()?.let { all[download.request.id] = it } }
        _progress.value = all
        main.removeCallbacks(tick)
        // A queued download waits for the network or a free slot, and its start comes as a change.
        if (all.values.any { it.status == DownloadStatus.Downloading }) {
            main.postDelayed(tick, TICK_MS)
        }
    }

    private fun Download.toProgress(): DownloadProgress? = when (state) {
        Download.STATE_COMPLETED -> DownloadProgress(DownloadStatus.Done, PERCENT_DONE)
        Download.STATE_DOWNLOADING -> DownloadProgress(DownloadStatus.Downloading, percentDownloaded.coerceAtLeast(0f))
        Download.STATE_FAILED -> DownloadProgress(DownloadStatus.Failed)
        // A download waiting, for Wi-Fi say, keeps what it has, so it shows that rather than 0%.
        Download.STATE_QUEUED, Download.STATE_STOPPED, Download.STATE_RESTARTING ->
            DownloadProgress(DownloadStatus.Queued, percentDownloaded.coerceAtLeast(0f))
        else -> null
    }

    private companion object {
        const val TAG = "Hihu"
        const val FOLDER = "downloads"
        const val STREAMED_FOLDER = "streamed"
        const val STREAMED_BYTES = 200L * 1024 * 1024
        const val PARALLEL = 2
        const val TICK_MS = 1000L

        /** Marks a download that may only run on a network that costs nothing per byte. */
        val WIFI_ONLY = byteArrayOf(1)

        /** Why a Wi-Fi-only download is stopped: the network costs per byte. */
        const val STOP_ON_MOBILE = 1
        const val PERCENT_DONE = 100f
    }
}
