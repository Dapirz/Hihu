package app.hihu.views.screens

import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.hihu.views.shared.SkeletonRows
import app.hihu.music.Song
import app.hihu.state.SongOrder
import app.hihu.state.NowPlaying
import app.hihu.state.Playback
import app.hihu.state.Playlists
import app.hihu.ui.HihuTheme
import app.hihu.ui.Icons
import app.hihu.views.chrome.SelectionBar
import app.hihu.views.R
import app.hihu.views.shared.ButtonLabel
import app.hihu.views.shared.CoverHeader
import app.hihu.views.shared.FloatingIconButton
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalIconButton
import app.hihu.views.chrome.CommonSongItems
import app.hihu.views.chrome.ConfirmDialog
import app.hihu.views.chrome.LocalSongActions
import app.hihu.views.chrome.MenuItem
import app.hihu.views.chrome.NameDialog
import app.hihu.views.shared.Artwork
import app.hihu.views.shared.Message
import app.hihu.views.shared.SongList

/**
 * One of the user's playlists: cover, name and song count over its songs. The ⋮ menu at the
 * top renames or deletes it; each song's menu removes or moves it.
 */
@Composable
fun PlaylistScreen(
    id: Long,
    playlists: Playlists,
    playback: Playback,
    now: NowPlaying,
    contentPadding: PaddingValues,
    onBack: () -> Unit,
    /** Called when songs of this playlist start playing, for Home's "Played lately". */
    onPlayed: () -> Unit = {},
    /** Whether this playlist is kept downloaded in full, songs added later included. */
    kept: Boolean = false,
    onKeep: (Boolean) -> Unit = {},
) {
    val m = HihuTheme.metrics
    val all by playlists.all.collectAsStateWithLifecycle()
    LaunchedEffect(id) { playlists.open(id) }
    val songs by remember(id) { playlists.songs(id) }.collectAsStateWithLifecycle(initialValue = null)
    val summary = all.firstOrNull { it.id == id }
    var renaming by rememberSaveable { mutableStateOf(false) }
    var deleting by rememberSaveable { mutableStateOf(false) }
    var menuOpen by remember { mutableStateOf(false) }
    var sortMenu by remember { mutableStateOf(false) }
    // While songs are being chosen, their bar takes the top and the floating buttons step aside.
    var choosing by remember { mutableStateOf(false) }

    // The cover runs under the status bar; back and the menu float over it.
    Box(Modifier.fillMaxSize()) {
        val list = songs
        when {
            list == null || summary == null -> Box(Modifier.statusBarsPadding().padding(top = m.playerTopButton + m.gapSm)) { SkeletonRows() }
            list.isEmpty() -> Column {
                Header(summary.name, summary.artworkUri, list, playback, onPlayed)
                Message(stringResource(R.string.playlist_empty))
            }
            else -> SongList(
                songs = list,
                playingId = now.songId,
                padding = PaddingValues(bottom = contentPadding.calculateBottomPadding()),
                onPlay = { index ->
                    onPlayed()
                    playback.play(list, index)
                },
                header = { Header(summary.name, summary.artworkUri, list, playback, onPlayed) },
                onMove = { from, to -> playlists.move(id, from, to) },
                selectionBar = { chosen, done ->
                    DisposableEffect(Unit) {
                        choosing = true
                        onDispose { choosing = false }
                    }
                    SelectionBar(
                        chosen,
                        done,
                        onRemove = { gone -> playlists.remove(id, gone.map(Song::id)) },
                        modifier = Modifier.statusBarsPadding(),
                    )
                },
                menu = { song, index, dismiss ->
                    CommonSongItems(song, dismiss)
                    MenuItem(R.string.remove_from_playlist) {
                        playlists.remove(id, song.id)
                        dismiss()
                    }
                    if (index > 0) MenuItem(R.string.move_up) {
                        playlists.move(id, index, index - 1)
                        dismiss()
                    }
                    if (index < list.lastIndex) MenuItem(R.string.move_down) {
                        playlists.move(id, index, index + 1)
                        dismiss()
                    }
                },
            )
        }
        if (!choosing) Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = m.gapLg, vertical = m.gapSm),
        ) {
            FloatingIconButton(Icons.back, stringResource(R.string.back), onClick = onBack)
            Box(Modifier.weight(1f))
            Box {
                FloatingIconButton(Icons.more, stringResource(R.string.more), onClick = { menuOpen = true })
                DropdownMenu(
                    expanded = menuOpen,
                    onDismissRequest = {
                        menuOpen = false
                        sortMenu = false
                    },
                ) {
                    // "Sort songs" turns the menu into the orders to pick from.
                    if (sortMenu) {
                        listOf(
                            SongOrder.Title to R.string.sort_title,
                            SongOrder.Artist to R.string.sort_artist,
                            SongOrder.Reversed to R.string.sort_reverse,
                        ).forEach { (order, label) ->
                            MenuItem(label) {
                                menuOpen = false
                                sortMenu = false
                                playlists.sort(id, order)
                            }
                        }
                        return@DropdownMenu
                    }
                    val actions = LocalSongActions.current
                    if (songs.orEmpty().any(actions.downloads::supports)) {
                        MenuItem(R.string.download_all) {
                            menuOpen = false
                            actions.download(songs.orEmpty())
                        }
                    }
                    // A switch in the menu: marked, songs added later are downloaded on Wi-Fi too.
                    val keptState = stringResource(if (kept) R.string.state_on else R.string.state_off)
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.keep_downloaded)) },
                        trailingIcon = {
                            if (kept) Icon(painterResource(Icons.check), contentDescription = null, Modifier.size(m.iconMd))
                        },
                        onClick = {
                            menuOpen = false
                            onKeep(!kept)
                        },
                        modifier = Modifier.semantics { stateDescription = keptState },
                    )
                    if (songs.orEmpty().size > 1) MenuItem(R.string.playlist_sort) { sortMenu = true }
                    MenuItem(R.string.playlist_rename) {
                        menuOpen = false
                        renaming = true
                    }
                    MenuItem(R.string.playlist_delete) {
                        menuOpen = false
                        deleting = true
                    }
                }
            }
        }
    }

    if (renaming && summary != null) {
        NameDialog(
            title = R.string.playlist_rename,
            initial = summary.name,
            confirm = R.string.save,
            onConfirm = {
                playlists.rename(id, it)
                renaming = false
            },
            onDismiss = { renaming = false },
        )
    }
    if (deleting && summary != null) {
        ConfirmDialog(
            message = stringResource(R.string.playlist_delete_confirm, summary.name),
            confirm = R.string.delete,
            onConfirm = {
                deleting = false
                playlists.delete(id)
                onBack()
            },
            onDismiss = { deleting = false },
        )
    }
}

@Composable
private fun Header(name: String, artworkUri: String?, songs: List<Song>, playback: Playback, onPlayed: () -> Unit) {
    val m = HihuTheme.metrics
    CoverHeader(artworkUri, name, pluralStringResource(R.plurals.library_count, songs.size, songs.size)) {
        FilledIconButton(
            onClick = { onPlayed(); playback.playAll(songs, shuffle = false) },
            enabled = songs.isNotEmpty(),
            modifier = Modifier.size(m.roundButtonLg),
        ) {
            Icon(painterResource(Icons.play), stringResource(R.string.play_all), Modifier.size(m.iconLg))
        }
        FilledTonalIconButton(
            onClick = { onPlayed(); playback.playAll(songs, shuffle = true) },
            enabled = songs.isNotEmpty(),
            modifier = Modifier.size(m.roundButton),
        ) {
            Icon(painterResource(Icons.shuffle), stringResource(R.string.shuffle), Modifier.size(m.iconMd))
        }
    }
}
