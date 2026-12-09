package app.hihu.views.screens

import app.hihu.views.chrome.MenuItem
import app.hihu.views.chrome.LocalSongActions
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.material3.DropdownMenu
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
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.hihu.views.shared.SkeletonRows
import app.hihu.music.CollectionKind
import app.hihu.music.Song
import app.hihu.state.NowPlaying
import app.hihu.state.OpenCollection
import app.hihu.state.Playback
import app.hihu.state.Radio
import app.hihu.ui.HihuTheme
import app.hihu.ui.Icons
import app.hihu.views.chrome.SelectionBar
import app.hihu.views.R
import app.hihu.views.shared.ButtonLabel
import app.hihu.views.shared.HeaderButtons
import app.hihu.views.chrome.CommonSongItems
import app.hihu.views.shared.CoverHeader
import app.hihu.views.shared.FloatingIconButton
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalIconButton
import app.hihu.views.shared.Message
import app.hihu.views.shared.SongList
import app.hihu.views.shared.collectionSubtitle
import app.hihu.views.shared.more

/**
 * An album or artist: the cover, title and Play all / Shuffle above its songs, which keep
 * loading as the list is scrolled. A mix plays through [radio], so it keeps going after the
 * songs shown here.
 */
@Composable
fun CollectionScreen(
    open: OpenCollection,
    playback: Playback,
    radio: Radio,
    now: NowPlaying,
    contentPadding: PaddingValues,
    onBack: () -> Unit,
    /** Called when songs of this collection start playing, for Home's "Played lately". */
    onPlayed: () -> Unit = {},
) {
    val m = HihuTheme.metrics
    val songs by open.songs.collectAsStateWithLifecycle()
    val padding = PaddingValues(bottom = contentPadding.calculateBottomPadding())
    val mix = remember(open.collection) { radio.isMix(open.collection) }
    val startingArtist by radio.startingArtist.collectAsStateWithLifecycle()
    val radioLoading = startingArtist == open.collection.id
    val artistRadio = remember(open.collection) {
        { radio.startArtist(open.collection) }.takeIf { radio.hasArtistRadio(open.collection) }
    }
    val gathering by open.gatheringAll.collectAsStateWithLifecycle()
    // A null start is Play all, which also turns shuffle off. A mix tops itself up as it plays;
    // anything else queues all its songs. Play all loads the pages not shown yet first; a tapped
    // song plays at once, and the rest of the songs join the queue once they are loaded.
    val play = { list: List<Song>, start: Int?, shuffle: Boolean ->
        onPlayed()
        when {
            mix -> radio.playMix(open.collection, list, start ?: 0, shuffle)
            shuffle || start == null -> open.withAll { playback.playAll(it, shuffle) }
            else -> {
                playback.play(list, start)
                val started = playback.generation
                open.withAll(shown = false) { all -> playback.extend(started, all.drop(list.size)) }
            }
        }
    }

    // The cover runs under the status bar; the back button floats over it, and steps aside while
    // songs are being chosen, when their bar takes the top.
    var choosing by remember { mutableStateOf(false) }
    Box(Modifier.fillMaxSize()) {
        when {
            songs.loading -> Column {
                Header(open, songs = emptyList(), total = null, play = play, onRadio = artistRadio, radioLoading = radioLoading)
                SkeletonRows()
            }
            songs.failed -> Box(Modifier.statusBarsPadding()) {
                Message(stringResource(R.string.collection_failed), stringResource(R.string.retry), open::retry)
            }
            songs.items.isEmpty() -> Box(Modifier.statusBarsPadding()) { Message(stringResource(R.string.collection_empty)) }
            else -> SongList(
                songs = songs.items,
                playingId = now.songId,
                padding = padding,
                onPlay = { index -> play(songs.items, index, false) },
                more = songs.more(open::loadMore),
                header = { Header(open, songs.items, songs.total, play, artistRadio, radioLoading, gathering) },
                selectionBar = { chosen, done ->
                    DisposableEffect(Unit) {
                        choosing = true
                        onDispose { choosing = false }
                    }
                    SelectionBar(chosen, done, modifier = Modifier.statusBarsPadding())
                },
                menu = { song, _, dismiss -> CommonSongItems(song, dismiss) },
            )
        }
        if (!choosing) Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = m.gapLg, vertical = m.gapSm),
        ) {
            FloatingIconButton(Icons.back, stringResource(R.string.back), onClick = onBack)
            Box(Modifier.weight(1f))
            // A mix has no end to download up to.
            if (!mix && songs.items.isNotEmpty()) DownloadAllMenu(open)
        }
    }
}

/**
 * The page's menu, with "Download all": every song of the album or artist, the pages not loaded
 * yet included, goes to the downloads. Each row then shows how far its download is.
 */
@Composable
private fun DownloadAllMenu(open: OpenCollection) {
    val actions = LocalSongActions.current
    var menuOpen by remember { mutableStateOf(false) }
    Box {
        FloatingIconButton(Icons.more, stringResource(R.string.more), onClick = { menuOpen = true })
        DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
            MenuItem(R.string.download_all) {
                menuOpen = false
                // Not shown on the play button, which would spin as if playing were on its way.
                open.withAll(shown = false) { all -> actions.download(all.filter(actions.downloads::supports)) }
            }
        }
    }
}

@Composable
private fun Header(
    open: OpenCollection,
    songs: List<Song>,
    total: Long?,
    play: (List<Song>, Int?, Boolean) -> Unit,
    onRadio: (() -> Unit)? = null,
    radioLoading: Boolean = false,
    /** Whether the rest of the songs are loading before they play, shown on Play all. */
    gathering: Boolean = false,
) {
    val m = HihuTheme.metrics
    // An album's length is only known once its page is open; an artist's count is subscribers.
    val collection = when (open.collection.kind) {
        CollectionKind.Album, CollectionKind.Playlist -> open.collection.copy(count = total ?: open.collection.count)
        CollectionKind.Artist -> open.collection
    }
    val playLabel = stringResource(R.string.play_all)
    val shuffleLabel = stringResource(R.string.shuffle)
    CoverHeader(collection.artworkUri, collection.title, collectionSubtitle(collection)) {
        FilledIconButton(
            onClick = { play(songs, null, false) },
            enabled = songs.isNotEmpty() && !gathering,
            modifier = Modifier.size(m.roundButtonLg),
        ) {
            when (gathering) {
                true -> CircularProgressIndicator(Modifier.size(m.iconMd), strokeWidth = m.spinnerStroke)
                false -> Icon(painterResource(Icons.play), playLabel, Modifier.size(m.iconLg))
            }
        }
        FilledTonalIconButton(
            onClick = { play(songs, null, true) },
            enabled = songs.isNotEmpty() && !gathering,
            modifier = Modifier.size(m.roundButton),
        ) {
            Icon(painterResource(Icons.shuffle), shuffleLabel, Modifier.size(m.iconMd))
        }
        if (onRadio != null) {
            val label = stringResource(R.string.artist_radio_label)
            // The radio's first page takes a moment; a spinner in place of the icon shows it is coming.
            FilledTonalIconButton(onClick = onRadio, enabled = !radioLoading, modifier = Modifier.size(m.roundButton)) {
                when (radioLoading) {
                    true -> CircularProgressIndicator(
                        Modifier.size(m.iconSm).semantics { contentDescription = label },
                        strokeWidth = m.spinnerStroke,
                    )
                    false -> Icon(painterResource(Icons.radio), label, Modifier.size(m.iconMd))
                }
            }
        }
    }
}
