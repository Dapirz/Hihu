package app.hihu

import android.app.Application
import android.content.ComponentName
import android.content.Intent
import android.net.ConnectivityManager
import android.app.Activity
import app.hihu.views.shared.trimCovers
import app.hihu.views.shared.keepCover
import app.hihu.views.shared.forgetCover
import app.hihu.views.shared.sweepCovers
import app.hihu.state.JapaneseReadings
import app.hihu.state.SleepTimer
import app.hihu.state.AutoLists
import app.hihu.state.SoundEffects
import app.hihu.state.DownloadExtras
import app.hihu.state.KeptPlaylists
import android.os.Bundle
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import app.hihu.state.LikedDownloads
import app.hihu.music.spotify.SpotifyPlaylists
import app.hihu.state.Backup
import app.hihu.state.BugReport
import app.hihu.state.DayLog
import app.hihu.state.TroubleLog
import app.hihu.state.RecentSources
import android.telephony.TelephonyManager
import app.hihu.state.Log
import java.util.Locale
import app.hihu.music.local.MediaStoreLibrary
import app.hihu.music.youtube.YouTubeMusic
import app.hihu.router.Destination
import app.hihu.router.Navigator
import app.hihu.state.Artists
import app.hihu.state.Collections
import app.hihu.state.Downloads
import app.hihu.state.Explore
import app.hihu.state.Favorites
import app.hihu.state.History
import app.hihu.state.HiddenSongs
import app.hihu.state.Listening
import app.hihu.state.Home
import app.hihu.state.Moods
import app.hihu.state.Library
import app.hihu.state.LinkOpener
import app.hihu.state.Playback
import app.hihu.state.PlaylistImport
import app.hihu.state.Playlists
import app.hihu.state.Preferences
import app.hihu.state.Radio
import app.hihu.state.SavedQueue
import app.hihu.state.Search
import app.hihu.state.SearchHistory
import app.hihu.state.SongChapters
import app.hihu.state.SongLyrics
import app.hihu.state.StreamQuality
import app.hihu.music.BestLyrics
import app.hihu.music.lrclib.Lrclib
import app.hihu.state.Store
import app.hihu.state.Updates
import app.hihu.views.shells.AppState
import app.hihu.state.Account
import app.hihu.state.AccountLikes
import app.hihu.state.AccountStatus
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.plus
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.io.File
import kotlin.system.exitProcess

/**
 * The composition root. This is the only place that names a concrete provider; everything else
 * sees the interfaces in the music module. State lives here so it outlives the activity.
 */
class HihuApplication : Application() {
    // Background work that fails where nothing catches it is logged, not a crash of the whole app.
    internal val scope = MainScope() + CoroutineExceptionHandler { _, e -> Log.e(TAG, "app: background work failed", e) }

    lateinit var state: AppState
        private set

    /** Sets the player's volume per song so loud songs are turned down. One per process. */
    lateinit var normalizer: Normalizer
        private set

    /** What went wrong while songs loaded, kept for a bug report. One per process. */
    lateinit var troubleLog: TroubleLog
        private set

    /** Downloads, and the data source the player reads through. One per process. */
    lateinit var offline: Offline
        private set

    override fun onCreate() {
        super.onCreate()
        // First, so that whatever goes wrong from here on is kept.
        val dayLog = keepLog()
        val preferences = Preferences(this)
        // Mobile data and other metered networks use their own quality; read as each song opens.
        val connectivity = getSystemService(ConnectivityManager::class.java)
        // A song can be played in another quality from the player, for that song only.
        lateinit var streamQuality: StreamQuality
        val youtube = YouTubeMusic(
            locale = contentLocale(),
            quality = { uri -> streamQuality.resolving(uri) },
            downloadQuality = { preferences.qualityDownload.value },
        )
        val store = Store(this)
        troubleLog = TroubleLog(File(filesDir, TROUBLE_FILE), scope)
        val history = History(store, scope)
        // Signed in, a heart is also a like on the account, sent by AccountLikes once it exists.
        lateinit var likes: AccountLikes
        lateinit var likedDownloads: LikedDownloads
        val favorites = Favorites(store, scope) { song, liked ->
            likes.toggled(song, liked)
            likedDownloads.toggled(song, liked)
        }
        lateinit var downloads: Downloads
        normalizer = Normalizer(this, youtube, preferences.normalize, scope) { uri ->
            downloads.songs.value.any { it.uri == uri }
        }
        offline = Offline(
            this,
            listOf(youtube),
            onDownload = normalizer::prefetch,
            keepStreamed = { preferences.keepStreamed.value },
            quality = { uri -> streamQuality.resolving(uri).name },
        )
        // Turned off, the songs kept from streaming are let go at once.
        scope.launch(Dispatchers.IO) { preferences.keepStreamed.collect { if (!it) offline.forgetStreamed() } }
        downloads = Downloads(offline, store, scope)
        val playback = Playback(
            context = this,
            service = ComponentName(this, PlaybackService::class.java),
            scope = scope,
            saved = SavedQueue(store),
            onSongStarted = history::record,
            versions = youtube,
            albumVersions = preferences.albumVersions,
            downloaded = downloads::isDone,
        )
        streamQuality = StreamQuality(playback, default = {
            when (connectivity.isActiveNetworkMetered) {
                true -> preferences.qualityMobile.value
                false -> preferences.quality.value
            }
        }, scope)
        val playlists = Playlists(store, scope)
        // A hidden song leaves the queue now, and signed in it is disliked on the account too.
        val artists = Artists(youtube, scope)
        val hidden = HiddenSongs(store, scope, names = artists::names, onArtistHidden = { rule -> playback.dropUpcoming(rule::hides) }) { song, gone ->
            if (gone) playback.drop(song.id)
            likes.disliked(song, gone)
        }
        // Signing in is optional; signed out, everything works anonymously.
        val account = Account(youtube, this, scope)
        likes = AccountLikes(youtube, account.status, store, scope)
        likedDownloads = LikedDownloads(
            enabled = preferences.downloadLikes,
            mobileToo = preferences.downloadLikesMobile,
            preferences = preferences,
            downloads = downloads,
            favorites = favorites::all,
            unmetered = { !connectivity.isActiveNetworkMetered },
        )
        val keptPlaylists = KeptPlaylists(
            playlists = playlists,
            downloads = downloads,
            preferences = preferences,
            unmetered = { !connectivity.isActiveNetworkMetered },
            scope = scope,
        )
        watchUnmetered(connectivity) {
            likedDownloads.downloadWaiting()
            keptPlaylists.onUnmetered()
        }
        // Allowing mobile data downloads the hearts that were waiting for Wi-Fi right away, as the setting says.
        scope.launch {
            preferences.downloadLikesMobile.collect { allowed -> if (allowed) likedDownloads.downloadWaiting() }
        }
        watchVisible()
        val device = MediaStoreLibrary(this)
        val radio = Radio(youtube, playback, preferences.autoplay, hidden.rule, history, favorites, scope)
        val playlistImport = PlaylistImport(youtube, listOf(SpotifyPlaylists(versionName())), youtube, playlists, scope)
        state = AppState(
            navigator = Navigator(Destination.Home),
            library = Library(device, scope),
            search = Search(youtube, youtube, scope, SearchHistory(store, scope)),
            artists = artists,
            collections = Collections(youtube, scope),
            playlists = playlists,
            favorites = favorites,
            history = history,
            playback = playback,
            radio = radio,
            // YouTube Music first: its timed lines follow the very recording that plays. LRCLIB
            // covers what it lacks, and the files on the phone, which YouTube Music does not know.
            streamQuality = streamQuality,
            lyrics = SongLyrics(
                BestLyrics(listOf(youtube, Lrclib(versionName()))) { preferences.lyricsWords.value },
                playback,
                store,
                // Kept apart from backups, as it can be fetched again.
                JapaneseReadings(File(noBackupFilesDir, "kuromoji")),
                preferences.lyricsLatin,
                preferences.lyricsWords,
                scope,
            ),
            chapters = SongChapters(youtube, playback, store, scope),
            explore = Explore(youtube, youtube, scope),
            home = Home(youtube, youtube, history, favorites, hidden.rule, scope),
            recentSources = RecentSources(store, playlists, scope),
            moods = Moods(youtube, scope),
            playlistImport = playlistImport,
            linkOpener = LinkOpener(youtube, radio, playlistImport, scope),
            downloads = downloads,
            hidden = hidden,
            listening = Listening(store, playback, scope),
            bugReport = BugReport(versionName(), this, dayLog, troubleLog, scope),
            backup = Backup(this, store, preferences, device, versionName(), scope, restart = ::restart),
            updates = Updates(versionName(), preferences, scope),
            loudness = normalizer::loudnessOf,
            links = youtube,
            preferences = preferences,
            account = account,
            sleepTimer = SleepTimer(playback, scope),
            soundEffects = SoundEffects(preferences, probe = { probeEqualizer() }, output = AudioOutputs(this).current, scope = scope),
            autoLists = AutoLists(store, offline, hidden.rule, scope),
        )
        followAccount(account)
        // A download keeps its cover and lyrics too, each when its setting is on.
        DownloadExtras(
            downloads = downloads,
            lyrics = state.lyrics,
            chapters = state.chapters,
            preferences = preferences,
            keepCover = { keepCover(this, it) },
            forgetCover = { forgetCover(this, it) },
            sweepCovers = { sweepCovers(this, it) },
            scope = scope,
        )
        // The home screen widget follows what plays.
        PlayerWidgetUpdater.start(this)
    }

    /**
     * Keeps Hihu's log lines of today and yesterday on the phone, Media3's warnings and a crash
     * included, for a bug report.
     */
    private fun keepLog(): DayLog {
        val days = DayLog(File(noBackupFilesDir, LOG_DIR))
        Log.kept = days
        val usual = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            runCatching { days.crash(thread, error) }
            usual?.uncaughtException(thread, error)
        }
        keepMediaLog(days)
        Log.i(TAG, "app: started, Hihu ${versionName()}")
        return days
    }

    /** Starts Hihu again in a new process, so every state holder reads what a restore wrote. */
    private fun restart() {
        // Pausing and flushing save the queue and position, which need a moment to reach the disk.
        state.playback.pause()
        state.playback.flush()
        scope.launch {
            delay(RESTART_AFTER_MS)
            // Stopped first, so Android does not bring the service back on its own.
            stopService(Intent(this@HihuApplication, PlaybackService::class.java))
            startActivity(Intent.makeRestartActivityTask(ComponentName(this@HihuApplication, MainActivity::class.java)))
            exitProcess(0)
        }
    }

    /**
     * Reloads home and explore when the account signs in or out, since both follow it, and drops
     * the open albums and playlists, which may be the account's private ones.
     */
    private fun followAccount(account: Account) {
        scope.launch {
            account.status.map { it is AccountStatus.SignedIn }.distinctUntilChanged().drop(1).collect {
                state.collections.clear()
                state.home.refresh()
                state.explore.refresh()
            }
        }
    }

    /**
     * Tells [offline] whether a screen of Hihu is showing, by counting the activities started, and
     * looks for a newer Hihu, and saves the weekly backup when due, as one shows.
     */
    private fun watchVisible() {
        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            private var started = 0
            override fun onActivityStarted(activity: Activity) {
                if (started++ == 0) Log.i(TAG, "app: on screen")
                offline.setVisible(true)
                state.updates.check()
                state.backup.saveIfDue()
            }
            override fun onActivityStopped(activity: Activity) {
                started = (started - 1).coerceAtLeast(0)
                if (started == 0) {
                    offline.setVisible(false)
                    Log.i(TAG, "app: out of sight")
                }
            }
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
            override fun onActivityResumed(activity: Activity) = Unit
            override fun onActivityPaused(activity: Activity) = Unit
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
            override fun onActivityDestroyed(activity: Activity) = Unit
        })
    }

    /** Runs [onUnmetered] whenever a network that costs nothing per byte, like Wi-Fi, connects. */
    private fun watchUnmetered(connectivity: ConnectivityManager, onUnmetered: suspend () -> Unit) {
        val unmetered = NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
            .build()
        connectivity.registerNetworkCallback(unmetered, object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                scope.launch { onUnmetered() }
            }
        })
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        trimCovers(level)
    }

    private fun versionName(): String =
        runCatching { packageManager.getPackageInfo(packageName, 0).versionName }.getOrNull() ?: "0"

    /**
     * The language of the phone, with the country of the SIM, then of the network, then of the
     * time zone, then of the phone's own setting. A phone set to English in Indonesia should
     * still get Indonesia's charts, and with two SIMs or in airplane mode the first two can be
     * empty. None of these needs a permission.
     */
    private fun contentLocale(): Locale {
        val telephony = getSystemService(TelephonyManager::class.java)
        val zone = runCatching { android.icu.util.TimeZone.getRegion(java.util.TimeZone.getDefault().id) }.getOrNull()
        val country = listOfNotNull(telephony?.simCountryIso, telephony?.networkCountryIso, zone)
            .firstOrNull { it.length == 2 && it != NO_REGION }
            ?.uppercase(Locale.ROOT)
            ?: Locale.getDefault().country
        return runCatching { Locale.Builder().setLanguage(Locale.getDefault().language).setRegion(country).build() }
            .getOrDefault(Locale.getDefault())
    }

    private companion object {
        const val TAG = "Hihu"
        const val RESTART_AFTER_MS = 500L
        const val TROUBLE_FILE = "trouble.log"
        const val LOG_DIR = "log"

        /** What ICU answers for a time zone that belongs to no country, like UTC. */
        const val NO_REGION = "001"
    }
}
