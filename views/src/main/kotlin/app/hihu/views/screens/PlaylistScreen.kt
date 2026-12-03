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
import app.hihu.state.NowPlaying
import app.hihu.state.Playback
import app.hihu.state.Playlists
import app.hihu.ui.HihuTheme
import app.hihu.ui.Icons
import app.hihu.views.chrome.SelectionBar
import app.hihu.views.R
import app.hihu.views.shared.ButtonLabel
import app.hihu.views.shared.HeaderButtons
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

    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(horizontal = m.gapXs)) {
            IconButton(onClick = onBack) {
                Icon(painterResource(Icons.back), stringResource(R.string.back), Modifier.size(m.iconMd))
            }
            Box(Modifier.weight(1f))
            Box {
                IconButton(onClick = { menuOpen = true }) {
                    Icon(painterResource(Icons.more), stringResource(R.string.more), Modifier.size(m.iconMd))
                }
                DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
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
        val list = songs
        when {
            list == null || summary == null -> SkeletonRows()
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
                selectionBar = { chosen, done -> SelectionBar(chosen, done) },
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
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier.fillMaxWidth().padding(horizontal = m.gapXl, vertical = m.gapLg),
    ) {
        Artwork(artworkUri, m.collectionArtwork, radius = m.radiusLg)
        Text(
            name,
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold,
            textAlign = TextAlign.Center,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = m.gapLg),
        )
        Text(
            pluralStringResource(R.plurals.library_count, songs.size, songs.size),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = m.gapXs),
        )
        HeaderButtons(Modifier.padding(top = m.gapLg)) {
            Button(onClick = { onPlayed(); playback.playAll(songs, shuffle = false) }, enabled = songs.isNotEmpty()) {
                Icon(painterResource(Icons.play), contentDescription = null, Modifier.size(m.iconSm))
                ButtonLabel(stringResource(R.string.play_all))
            }
            FilledTonalButton(onClick = { onPlayed(); playback.playAll(songs, shuffle = true) }, enabled = songs.isNotEmpty()) {
                Icon(painterResource(Icons.shuffle), contentDescription = null, Modifier.size(m.iconSm))
                ButtonLabel(stringResource(R.string.shuffle))
            }
        }
    }
}
