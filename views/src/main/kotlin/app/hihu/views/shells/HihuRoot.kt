package app.hihu.views.shells

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.VisibilityThreshold
import app.hihu.ui.Motion
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.ui.unit.IntOffset
import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.platform.LocalContext
import app.hihu.views.shared.LocalSongBadges
import app.hihu.views.shared.RowBadge
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.TextButton
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Alignment
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionLayout
import app.hihu.views.shared.CoverTransition
import app.hihu.views.shared.SongsSaver
import app.hihu.views.chrome.DeletedSnackbar
import app.hihu.views.chrome.ConfirmDialog
import app.hihu.views.shared.LocalCoverTransition
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.hihu.music.Collection
import app.hihu.music.KnownLoudness
import app.hihu.music.SearchKind
import app.hihu.music.Mood
import app.hihu.music.Song
import app.hihu.router.Destination
import app.hihu.router.Navigator
import app.hihu.state.Appearance
import app.hihu.state.Artists
import app.hihu.state.Collections
import app.hihu.state.DownloadStatus
import app.hihu.state.Downloads
import app.hihu.state.Explore
import app.hihu.state.Favorites
import app.hihu.state.History
import app.hihu.state.Home
import app.hihu.state.Moods
import app.hihu.state.Library
import app.hihu.state.NowPlaying
import app.hihu.state.Playback
import app.hihu.state.PlaylistImport
import app.hihu.state.Playlists
import app.hihu.state.Preferences
import app.hihu.state.Radio
import app.hihu.state.Search
import app.hihu.state.SongChapters
import app.hihu.state.SongLyrics
import app.hihu.state.StreamQuality
import app.hihu.ui.HihuTheme
import app.hihu.ui.Icons
import app.hihu.views.shared.colors
import app.hihu.views.shared.rememberCoverSeed
import app.hihu.views.R
import app.hihu.views.chrome.ImportDialog
import app.hihu.views.chrome.LocalSongActions
import app.hihu.views.chrome.MiniPlayer
import app.hihu.views.chrome.NameDialog
import app.hihu.views.chrome.PlaylistPicker
import app.hihu.views.chrome.SongActions
import app.hihu.views.screens.CollectionScreen
import app.hihu.views.screens.ExploreScreen
import app.hihu.views.screens.HomeScreen
import app.hihu.views.screens.LibraryScreen
import app.hihu.views.screens.LibrarySection
import app.hihu.views.screens.MoodScreen
import app.hihu.views.screens.PlayerScreen
import app.hihu.views.screens.PlaylistScreen
import app.hihu.views.screens.QueueScreen
import app.hihu.views.screens.SearchScreen
import app.hihu.views.screens.SettingsScreen
import app.hihu.views.screens.SignInScreen
import app.hihu.state.Account
import app.hihu.state.SleepTimer
import app.hihu.state.AutoLists
import app.hihu.state.SoundEffects
import app.hihu.ui.COMPACT_HEIGHT
import app.hihu.ui.COMPACT_SCALE
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.height
import app.hihu.state.HiddenSongs
import app.hihu.state.Listening
import app.hihu.views.chrome.SongInfoSheet
import app.hihu.state.Backup
import app.hihu.state.BugReport
import app.hihu.state.LinkOpener
import app.hihu.views.chrome.OpenedLink
import app.hihu.views.screens.BackupHost
import app.hihu.views.screens.BackupPickers
import app.hihu.state.Updates
import app.hihu.state.RecentSources
import app.hihu.music.PlaylistLinks

/** Everything the UI reads and drives, built once by the app module. */
class AppState(
    val navigator: Navigator,
    val library: Library,
    val search: Search,
    val artists: Artists,
    val collections: Collections,
    val playlists: Playlists,
    val favorites: Favorites,
    val history: History,
    val playback: Playback,
    val radio: Radio,
    val lyrics: SongLyrics,
    /** The chapters of the track playing, for the player. */
    val chapters: SongChapters,
    /** The quality each streamed song opens in, and the pick for the song playing. */
    val streamQuality: StreamQuality,
    val explore: Explore,
    val home: Home,
    /** The albums and playlists played from lately, for Home. */
    val recentSources: RecentSources,
    val moods: Moods,
    val playlistImport: PlaylistImport,
    /** Opens the links other apps send. */
    val linkOpener: LinkOpener,
    val downloads: Downloads,
    val hidden: HiddenSongs,
    /** How long each song is heard, for the listening statistics. */
    val listening: Listening,
    /** The log to attach to a bug report. */
    val bugReport: BugReport,
    /** What Hihu keeps, saved to a file and brought back. */
    val backup: Backup,
    /** Whether a newer Hihu is out on GitHub. */
    val updates: Updates,
    /** How many decibels a song is louder than usual, as kept on the device, or null when not known. */
    val loudness: (uri: String) -> KnownLoudness,
    /** Song links to share, from the provider that has them. */
    val links: PlaylistLinks,
    val preferences: Preferences,
    /** The YouTube Music account, signed in or not. */
    val account: Account,
    /** Pauses the music after a while, or at the end of the song. */
    val sleepTimer: SleepTimer,
    /** The phone's equalizer on the music. */
    val soundEffects: SoundEffects,
    /** The lists Hihu makes on its own: songs kept from streaming, and the top 50. */
    val autoLists: AutoLists,
)

/**
 * The whole UI. The app module builds the state objects and hands them in; nothing below this
 * point creates a player, a provider or a database. It also hosts the playlist dialogs, so any
 * song's menu can open them.
 */
@Composable
fun HihuRoot(app: AppState) {
    val appearance by app.preferences.appearance.collectAsStateWithLifecycle()
    val dark = when (appearance) {
        Appearance.System -> null
        Appearance.Light -> false
        Appearance.Dark -> true
    }
    val palette by app.preferences.palette.collectAsStateWithLifecycle()
    val black by app.preferences.black.collectAsStateWithLifecycle()
    // Asked for in Settings, the whole app takes its colours from the song playing.
    val coverColors by app.preferences.coverColors.collectAsStateWithLifecycle()
    val artwork by remember(app.playback) { app.playback.state.map { it.song?.artworkUri }.distinctUntilChanged() }
        .collectAsStateWithLifecycle(app.playback.state.value.song?.artworkUri)
    val cover = rememberCoverSeed(artwork.takeIf { coverColors })
    // Songs waiting for a playlist: first the picker, then the name dialog for a new one.
    var picking by rememberSaveable(stateSaver = SongsSaver) { mutableStateOf<List<Song>?>(null) }
    var naming by rememberSaveable(stateSaver = SongsSaver) { mutableStateOf<List<Song>?>(null) }
    // Songs waiting for a yes before they are hidden, and an artist likewise.
    var hiding by rememberSaveable(stateSaver = SongsSaver) { mutableStateOf<List<Song>?>(null) }
    var hidingArtist by rememberSaveable { mutableStateOf<String?>(null) }
    // The song whose info sheet is open.
    var info by remember { mutableStateOf<Song?>(null) }
    // The import dialog, open with the link it starts from; a link shared from another app opens it.
    var importing by rememberSaveable { mutableStateOf<String?>(null) }
    val shared by app.playlistImport.pending.collectAsStateWithLifecycle()
    LaunchedEffect(shared) {
        shared?.let {
            importing = it
            app.playlistImport.takePending()
        }
    }
    val context = LocalContext.current
    val askNotifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    val actions = remember(app) {
        SongActions(
            playback = app.playback,
            favorites = app.favorites,
            downloads = app.downloads,
            hidden = app.hidden,
            radio = app.radio,
            links = app.links,
            pickPlaylist = { picking = it },
            download = { songs ->
                // The progress notification needs this on Android 13 and newer; downloads run either way.
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                    context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
                ) {
                    askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
                }
                app.downloads.download(songs)
            },
            artists = app.artists,
            openArtist = { name -> openArtist(app, name) },
            hide = { hiding = it },
            hideArtist = { hidingArtist = it },
            showInfo = { info = it },
        )
    }
    val progress by app.downloads.progress.collectAsStateWithLifecycle()
    val badges = remember(progress) {
        progress.mapNotNull { (id, p) ->
            when (p.status) {
                DownloadStatus.Done -> id to RowBadge.Downloaded
                DownloadStatus.Downloading, DownloadStatus.Queued -> id to RowBadge.Downloading(p.percent.toInt())
                DownloadStatus.Failed -> id to RowBadge.Failed
            }
        }.toMap()
    }

    // A short window, like Samsung's pop-up view over a game, gets the compact sizes and draws
    // everything a little smaller, as if zoomed out, so more of each screen fits.
    BoxWithConstraints {
        val compact = maxHeight < COMPACT_HEIGHT
        val density = LocalDensity.current
        val shown = when (compact) {
            true -> Density(density.density * COMPACT_SCALE, density.fontScale)
            false -> density
        }
        CompositionLocalProvider(LocalDensity provides shown) {
            HihuTheme(dark = dark, colors = palette.colors, black = black, compact = compact, cover = cover) {
                CompositionLocalProvider(LocalSongActions provides actions, LocalSongBadges provides badges) {
                    BackupHost(app.backup) { pickers ->
                        Screens(
                            app,
                            pickers,
                            onNewPlaylist = { naming = emptyList() },
                            onImportPlaylist = { importing = "" },
                            onSaveQueue = { naming = it },
                        )
                    }
                    Dialogs(app, picking, naming, onPicking = { picking = it }, onNaming = { naming = it })
                    hiding?.let { songs ->
                        ConfirmDialog(
                            message = pluralStringResource(R.plurals.hide_confirm, songs.size, songs.size),
                            confirm = R.string.hide_song,
                            onConfirm = {
                                songs.forEach(app.hidden::hide)
                                hiding = null
                            },
                            onDismiss = { hiding = null },
                        )
                    }
                    hidingArtist?.let { name ->
                        ConfirmDialog(
                            message = stringResource(R.string.hide_artist_confirm, name),
                            confirm = R.string.hide_artist_yes,
                            onConfirm = {
                                app.hidden.hideArtist(name)
                                hidingArtist = null
                            },
                            onDismiss = { hidingArtist = null },
                        )
                    }
                    info?.let { song ->
                        SongInfoSheet(song, app.playback, app.preferences, app.loudness, onDismiss = { info = null })
                    }
                    OpenedLink(
                        opener = app.linkOpener,
                        onPlayer = { app.navigator.push(Destination.Player) },
                        onPage = { collection ->
                            app.collections.open(collection)
                            app.navigator.push(Destination.Collection(collection.id))
                        },
                    )
                    importing?.let { link ->
                        ImportDialog(
                            importer = app.playlistImport,
                            initial = link,
                            onOpen = { id ->
                                importing = null
                                app.navigator.push(Destination.Playlist(id))
                            },
                            onDismiss = { importing = null },
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
private fun Screens(app: AppState, backup: BackupPickers, onNewPlaylist: () -> Unit, onImportPlaylist: () -> Unit, onSaveQueue: (List<Song>) -> Unit) {
    val m = HihuTheme.metrics
    val navigator = app.navigator
    val stack by navigator.stack.collectAsStateWithLifecycle()
    // Without the position, which ticks twice a second: only the player and the mini player's line
    // read it, each on its own, so the screens under them are not redrawn with every tick.
    val still = remember(app.playback) { app.playback.state.map { it.copy(positionMs = 0) }.distinctUntilChanged() }
    val now by still.collectAsStateWithLifecycle(app.playback.state.value.copy(positionMs = 0))
    val keptPlaylists by app.preferences.keptPlaylists.collectAsStateWithLifecycle()
    // Home's shuffle button plays songs new to the user, grown from what they hearted and played.
    val hearted by app.favorites.songs.collectAsStateWithLifecycle()
    val played by app.history.recent.collectAsStateWithLifecycle()
    val discovering by app.radio.discovering.collectAsStateWithLifecycle()
    val canDiscover = remember(hearted, played) { app.radio.canDiscover(hearted, played) }
    // Home's mood chips and Search's browse grid come from the explore feed, asked for once.
    val explorePage by app.explore.page.collectAsStateWithLifecycle()
    LaunchedEffect(app.explore) { app.explore.openFeed() }
    // Each screen keeps what it saves, like how far its list is scrolled, while another covers it.
    val saved = rememberSaveableStateHolder()
    val openSettings = { navigator.push(Destination.Settings) }
    val openCollection = { collection: Collection ->
        app.collections.open(collection)
        navigator.push(Destination.Collection(collection.id))
    }
    val openMood = { mood: Mood ->
        app.moods.open(mood)
        navigator.push(Destination.Mood(mood.ref, mood.title))
    }
    // A song from a feed plays like YouTube Music: it, then its radio, not the rest of the row.
    val playFromFeed = { song: Song, _: List<Song> -> app.radio.start(song) }

    BackHandler(enabled = stack.size > 1) { navigator.pop() }

    // The library's chosen chip lives here, not in the library screen, so it is still chosen
    // after the player or a playlist has covered the library and gone again.
    var librarySection by rememberSaveable { mutableStateOf<LibrarySection?>(null) }

    // The player, the queue, settings and sign-in cover the tabs; the tabs and what is opened
    // from them share the bottom bar. Each layer changes with a short slide and fade.
    val top = stack.last()
    val overlay = top.takeIf(::isOverlay)
    val base = stack.lastOrNull { !isOverlay(it) } ?: Destination.Home
    // Undo for a deleted playlist shows above the bottom bar, whichever screen it was deleted from.
    val snackbar = remember { SnackbarHostState() }
    DeletedSnackbar(app.playlists, snackbar)
    // The playing song's cover moves between the mini player and the full player as one picture.
    SharedTransitionLayout {
        val shared = this
        AnimatedContent(
            targetState = overlay,
            transitionSpec = { overlayTransition(initialState, targetState) },
            label = "overlay",
        ) { shown ->
            val cover = CoverTransition(shared, this)
            when (shown) {
                Destination.Player -> Scaffold { _ ->
                    CompositionLocalProvider(LocalCoverTransition provides cover) {
                        val live by app.playback.state.collectAsStateWithLifecycle()
                        saved.SaveableStateProvider("player") {
                            PlayerScreen(live, app.playback, app.lyrics, app.chapters, app.preferences, app.streamQuality, app.sleepTimer, app.soundEffects, onClose = { navigator.pop() }, onQueue = { navigator.push(Destination.Queue) })
                        }
                    }
                }
                Destination.Queue -> Scaffold { _ ->
                    QueueScreen(app.playback, app.radio, now, onSave = onSaveQueue, onClose = { navigator.pop() })
                }
                Destination.Settings -> Scaffold { _ ->
                    SettingsScreen(
                        app.preferences,
                        app.downloads,
                        app.hidden,
                        app.bugReport,
                        app.updates,
                        backup,
                        app.account,
                        app.soundEffects,
                        onSignIn = { navigator.push(Destination.SignIn) },
                        onBack = { navigator.pop() },
                    )
                }
                Destination.SignIn -> Scaffold { _ ->
                    SignInScreen(app.account, onDone = { navigator.pop() }, onBack = { navigator.pop() })
                }
                else -> Scaffold(snackbarHost = { SnackbarHost(snackbar) }, bottomBar = {
                    CompositionLocalProvider(LocalCoverTransition provides cover) {
                        BottomChrome(navigator.tab, now, navigator, app.playback)
                    }
                }) { padding ->
                    // A soft wash of the theme's colour behind the big titles at the top.
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .height(m.headerGlow)
                            .background(Brush.verticalGradient(listOf(MaterialTheme.colorScheme.primaryContainer.copy(alpha = GLOW_ALPHA), Color.Transparent))),
                    )
                    AnimatedContent(
                        targetState = base to stack.size,
                        transitionSpec = { screenTransition(initialState, targetState) },
                        contentKey = { it.first },
                        label = "screen",
                    ) { (current, _) ->
                        saved.SaveableStateProvider(current.toString()) {
                        when (current) {
                            Destination.Search -> SearchScreen(
                                search = app.search,
                                playback = app.playback,
                                radio = app.radio,
                                now = now,
                                contentPadding = padding,
                                onOpen = openCollection,
                                onSettings = openSettings,
                                moods = explorePage.feed?.moods.orEmpty(),
                                onMood = openMood,
                            )
                            Destination.Home -> HomeScreen(
                                home = app.home,
                                recentSources = app.recentSources,
                                contentPadding = padding,
                                onOpenPlaylist = { navigator.push(Destination.Playlist(it)) },
                                onSongs = playFromFeed,
                                onOpen = openCollection,
                                onSettings = openSettings,
                                onShuffle = app.radio::discover.takeIf { canDiscover },
                                shuffling = discovering,
                                moods = explorePage.feed?.moods.orEmpty(),
                                onMood = openMood,
                                updates = app.updates,
                            )
                            Destination.Explore -> ExploreScreen(
                                explore = app.explore,
                                playback = app.playback,
                                now = now,
                                contentPadding = padding,
                                onSongs = playFromFeed,
                                onOpen = openCollection,
                                onMood = openMood,
                                onSettings = openSettings,
                            )
                            is Destination.Mood -> when (val open = app.moods[current.ref]) {
                                null -> LaunchedEffect(current) { navigator.pop() }
                                else -> MoodScreen(open, padding, onSongs = playFromFeed, onOpen = openCollection, onBack = { navigator.pop() })
                            }
                            Destination.Library -> LibraryScreen(
                                library = app.library,
                                playlists = app.playlists,
                                favorites = app.favorites,
                                downloads = app.downloads,
                                history = app.history,
                                listening = app.listening,
                                autoLists = app.autoLists,
                                playback = app.playback,
                                now = now,
                                contentPadding = padding,
                                onSettings = openSettings,
                                onOpenPlaylist = { navigator.push(Destination.Playlist(it)) },
                                onNewPlaylist = onNewPlaylist,
                                onImportPlaylist = onImportPlaylist,
                                section = librarySection,
                                onSection = { librarySection = it },
                                account = app.account,
                                onOpenCollection = openCollection,
                                onSignIn = { navigator.push(Destination.SignIn) },
                                preferences = app.preferences,
                            )
                            is Destination.Collection -> when (val open = app.collections[current.id]) {
                                null -> LaunchedEffect(current) { navigator.pop() }
                                else -> CollectionScreen(
                                    open,
                                    app.playback,
                                    app.radio,
                                    now,
                                    padding,
                                    onBack = { navigator.pop() },
                                    onPlayed = { app.recentSources.record(open.collection) },
                                )
                            }
                            is Destination.Playlist -> PlaylistScreen(
                                id = current.id,
                                playlists = app.playlists,
                                playback = app.playback,
                                now = now,
                                contentPadding = padding,
                                onBack = { navigator.pop() },
                                onPlayed = { app.recentSources.recordLocal(current.id) },
                                kept = current.id in keptPlaylists,
                                onKeep = { app.preferences.setKept(current.id, it) },
                            )
                            else -> Unit
                        }
                        }
                    }
                }
            }
        }
    }
}

/**
 * Opens the page of the artist [name] once it is found, over the tab the player or queue covers;
 * when no artist goes by that name, searches for artists by it instead.
 */
private fun openArtist(app: AppState, name: String) {
    val navigator = app.navigator
    val uncover = {
        while (isOverlay(navigator.stack.value.last()) && navigator.pop()) {
            // pop() in the condition does the work.
        }
    }
    // The answer is used only while the user is still where they asked; after going elsewhere it
    // would pull them away.
    val asked = navigator.stack.value
    app.artists.find(
        name,
        onFound = { artist ->
            if (navigator.stack.value != asked) return@find
            uncover()
            app.collections.open(artist)
            navigator.push(Destination.Collection(artist.id))
        },
        onMissing = {
            if (navigator.stack.value != asked) return@find
            uncover()
            app.search.select(SearchKind.Artists)
            app.search.submit(name)
            navigator.select(Destination.Search)
        },
    )
}

/** Whether [destination] covers the whole screen, bottom bar and all. */
private fun isOverlay(destination: Destination) = when (destination) {
    Destination.Player, Destination.Queue, Destination.Settings, Destination.SignIn -> true
    else -> false
}

/** The player rises from the bottom and sinks back; the other full screens slide in from the side. */
private fun overlayTransition(from: Destination?, to: Destination?): ContentTransform {
    val spec = Motion.move(IntOffset.VisibilityThreshold)
    val fade = Motion.fade<Float>()
    val player = to == Destination.Player || (to == null && from == Destination.Player)
    val opening = to != null && (from == null || from == Destination.Player)
    return when {
        player && opening -> (slideInVertically(spec) { it / SLIDE_PART } + fadeIn(fade)) togetherWith fadeOut(fade)
        player -> fadeIn(fade) togetherWith (slideOutVertically(spec) { it / SLIDE_PART } + fadeOut(fade))
        opening -> (slideInHorizontally(spec) { it / SLIDE_PART } + fadeIn(fade)) togetherWith fadeOut(fade)
        to == null -> fadeIn(fade) togetherWith (slideOutHorizontally(spec) { it / SLIDE_PART } + fadeOut(fade))
        else -> fadeIn(fade) togetherWith fadeOut(fade)
    }
}

/** Opening something slides it in from the right and going back slides it away; tabs just fade. */
private fun screenTransition(from: Pair<Destination, Int>, to: Pair<Destination, Int>): ContentTransform {
    val spec = Motion.move(IntOffset.VisibilityThreshold)
    val fade = Motion.fade<Float>()
    return when {
        to.second > from.second -> (slideInHorizontally(spec) { it / SLIDE_PART } + fadeIn(fade)) togetherWith fadeOut(fade)
        to.second < from.second -> fadeIn(fade) togetherWith (slideOutHorizontally(spec) { it / SLIDE_PART } + fadeOut(fade))
        else -> fadeIn(fade) togetherWith fadeOut(fade)
    }
}

/** Screens slide this fraction of their size, not all the way, so the move stays light. */
private const val SLIDE_PART = 4

/** The playlist picker and the new-playlist name dialog, when either is open. */
@Composable
private fun Dialogs(
    app: AppState,
    picking: List<Song>?,
    naming: List<Song>?,
    onPicking: (List<Song>?) -> Unit,
    onNaming: (List<Song>?) -> Unit,
) {
    val playlists by app.playlists.all.collectAsStateWithLifecycle()
    // Songs headed for a playlist that already holds some of them, waiting for the user to choose.
    var doubledId by rememberSaveable { mutableStateOf<Long?>(null) }
    var doubledSongs by rememberSaveable(stateSaver = SongsSaver) { mutableStateOf<List<Song>?>(null) }
    val doubled = doubledId?.let { id -> doubledSongs?.let { id to it } }
    val setDoubled = { value: Pair<Long, List<Song>>? ->
        doubledId = value?.first
        doubledSongs = value?.second
    }
    if (picking != null) {
        PlaylistPicker(
            playlists = playlists,
            onPick = { id ->
                val there = app.playlists.members.value[id].orEmpty()
                when (picking.any { it.id in there }) {
                    true -> setDoubled(id to picking)
                    false -> app.playlists.add(id, picking)
                }
                onPicking(null)
            },
            onNew = {
                onNaming(picking)
                onPicking(null)
            },
            onDismiss = { onPicking(null) },
        )
    }
    doubled?.let { (id, songs) ->
        val there = app.playlists.members.value[id].orEmpty()
        val fresh = songs.filter { it.id !in there }
        val repeats = songs.size - fresh.size
        // A playlist holds each song once, so the repeats cannot go in; the rest can, if there are any.
        AlertDialog(
            onDismissRequest = { setDoubled(null) },
            text = { Text(pluralStringResource(R.plurals.playlist_already_has, repeats, repeats)) },
            confirmButton = {
                when (fresh.isEmpty()) {
                    true -> TextButton(onClick = { setDoubled(null) }) { Text(stringResource(R.string.cancel)) }
                    false -> TextButton(onClick = {
                        app.playlists.add(id, fresh)
                        setDoubled(null)
                    }) { Text(stringResource(R.string.playlist_skip_repeats)) }
                }
            },
            dismissButton = {
                if (fresh.isNotEmpty()) TextButton(onClick = { setDoubled(null) }) { Text(stringResource(R.string.cancel)) }
            },
        )
    }
    if (naming != null) {
        NameDialog(
            title = R.string.playlist_new,
            initial = "",
            confirm = R.string.create,
            onConfirm = { name ->
                app.playlists.create(name, naming)
                onNaming(null)
            },
            onDismiss = { onNaming(null) },
        )
    }
}

/**
 * Two floating pieces over the content, which scrolls on behind them: the mini player when
 * something is loaded, and under it, apart, the tabs. Short on height, the tabs drop their labels.
 */
@Composable
private fun BottomChrome(current: Destination.Tab, now: NowPlaying, navigator: Navigator, playback: Playback) {
    val m = HihuTheme.metrics
    Column(
        verticalArrangement = Arrangement.spacedBy(m.gapSm),
        modifier = Modifier
            .navigationBarsPadding()
            .padding(start = m.gapMd, end = m.gapMd, bottom = m.gapSm)
            .fillMaxWidth(),
    ) {
        if (now.songId != null) {
            // The live state is read only inside the line's drawing, never here.
            val live = playback.state.collectAsStateWithLifecycle()
            MiniPlayer(
                now = now,
                played = {
                    val state = live.value
                    when (state.durationMs > 0) {
                        true -> (state.positionMs.toFloat() / state.durationMs).coerceIn(0f, 1f)
                        false -> 0f
                    }
                },
                onOpen = { navigator.push(Destination.Player) },
                onToggle = playback::toggle,
                onPrevious = playback::previous,
                onNext = playback::next,
            )
        }
        Surface(
            color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = NAV_ALPHA),
            shape = RoundedCornerShape(m.radiusSheet),
            shadowElevation = m.navShadow,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .height(if (m.compact) m.roundButton else m.navBarHeight)
                    .padding(m.gapXs),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Destination.tabs.forEach { tab ->
                    val (icon, label) = when (tab) {
                        Destination.Home -> Icons.home to R.string.tab_home
                        Destination.Search -> Icons.search to R.string.tab_search
                        Destination.Explore -> Icons.explore to R.string.tab_explore
                        Destination.Library -> Icons.library to R.string.tab_library
                    }
                    NavItem(
                        selected = tab == current,
                        icon = icon,
                        label = stringResource(label),
                        modifier = Modifier.weight(1f),
                        onClick = { navigator.select(tab) },
                    )
                }
            }
        }
    }
}

/** One tab in the floating bar: its icon over its name, on a lit pill when it is the one showing. */
@Composable
private fun NavItem(selected: Boolean, icon: Int, label: String, modifier: Modifier, onClick: () -> Unit) {
    val m = HihuTheme.metrics
    val colors = MaterialTheme.colorScheme
    val content = when (selected) {
        true -> colors.onSecondaryContainer
        false -> colors.onSurfaceVariant
    }
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
        modifier = modifier
            .fillMaxHeight()
            .clip(RoundedCornerShape(m.radiusPill))
            .background(if (selected) colors.secondaryContainer else Color.Transparent)
            .selectable(selected = selected, role = Role.Tab, onClick = onClick),
    ) {
        Icon(painterResource(icon), contentDescription = if (m.compact) label else null, tint = content, modifier = Modifier.size(m.iconMd))
        if (!m.compact) Text(label, style = MaterialTheme.typography.labelMedium, color = content, maxLines = 1)
    }
}

/** How solid the floating bar is; a little of the list shows through. */
private const val NAV_ALPHA = 0.98f

/** How strong the theme's colour is at the very top of a tab. */
private const val GLOW_ALPHA = 0.45f
