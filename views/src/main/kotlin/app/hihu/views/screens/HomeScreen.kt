package app.hihu.views.screens

import androidx.compose.material3.IconButton
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import app.hihu.views.shared.SkeletonShelves
import app.hihu.state.RecentSources
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Button
import androidx.compose.material3.AssistChip
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import app.hihu.music.Mood
import app.hihu.views.shared.ButtonLabel
import java.time.LocalTime
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import app.hihu.ui.Icons
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.hihu.music.Collection
import app.hihu.music.SearchResult
import app.hihu.music.Song
import app.hihu.state.Home
import app.hihu.state.PersonalRow
import app.hihu.state.Updates
import app.hihu.ui.HihuTheme
import app.hihu.views.R
import app.hihu.views.chrome.CommonSongItems
import app.hihu.views.chrome.UpdateCard
import app.hihu.views.shared.LoadMoreNearEnd
import app.hihu.views.shared.ScreenTitle
import app.hihu.views.shared.ShelfView
import app.hihu.views.shared.more
import app.hihu.views.shared.moreFooter

/**
 * The Home tab: rows made from Hihu's own history and favourites first, then YouTube Music's
 * home shelves, which keep coming as the list scrolls. Nothing here needs an account.
 */
@Composable
fun HomeScreen(
    home: Home,
    recentSources: RecentSources,
    contentPadding: PaddingValues,
    onOpenPlaylist: (Long) -> Unit,
    onSongs: (Song, List<Song>) -> Unit,
    onOpen: (Collection) -> Unit,
    onSettings: () -> Unit,
    /** Plays songs new to the user in a random order; null hides the button, with nothing to grow them from. */
    onShuffle: (() -> Unit)? = null,
    /** Whether the songs for [onShuffle] are being fetched; the button spins meanwhile. */
    shuffling: Boolean = false,
    /** YouTube Music's moods and genres, a chip each under the title; empty until they load. */
    moods: List<Mood> = emptyList(),
    onMood: (Mood) -> Unit = {},
    /** Tells of a newer Hihu under the title; null leaves the notice out. */
    updates: Updates? = null,
) {
    val m = HihuTheme.metrics
    val personal by home.personal.collectAsStateWithLifecycle()
    val releases by home.releases.collectAsStateWithLifecycle()
    val shelves by home.shelves.collectAsStateWithLifecycle()
    val recent by recentSources.recent.collectAsStateWithLifecycle()
    // A card of a local playlist opens Hihu's own playlist screen; the rest open as usual.
    val openRecent = { collection: Collection ->
        when (val local = RecentSources.localPlaylist(collection)) {
            null -> onOpen(collection)
            else -> onOpenPlaylist(local)
        }
    }
    val recentShelf: @Composable () -> Unit = {
        ShelfView(
            title = stringResource(R.string.home_recent_sources),
            items = recent.map { SearchResult.Group(it.collection) },
            onSong = onSongs,
            onOpen = openRecent,
        )
    }
    // "Played lately" follows "Keep listening", or leads when there is no such row.
    val recentAfter = personal.indexOfFirst { it is PersonalRow.KeepListening }
    val list = rememberLazyListState()
    val more = shelves.more(home::loadMore)

    val update = updates?.notice?.collectAsStateWithLifecycle()?.value

    LaunchedEffect(home) { home.open() }
    // A list keeps its first row in place, so one added above it would arrive out of sight.
    LaunchedEffect(update) {
        if (update != null && list.firstVisibleItemIndex <= 1 && list.firstVisibleItemScrollOffset == 0) list.scrollToItem(0)
    }
    LoadMoreNearEnd(list, more)

    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().statusBarsPadding()) {
            // A short window keeps the list in sight: the shuffle sits up by the title as a plain
            // button, and the moods, which Explore and Search show too, stay off.
            ScreenTitle(
                stringResource(greeting()),
                onSettings = onSettings,
                modifier = Modifier.padding(vertical = m.titleGap),
                actions = { if (m.compact) onShuffle?.let { ShuffleIcon(shuffling, it) } },
            )
            LazyColumn(state = list, contentPadding = PaddingValues(bottom = contentPadding.calculateBottomPadding() + m.gapLg)) {
                if (updates != null && update != null) item(key = "update") { UpdateCard(update, updates) }
                if (!m.compact) {
                    onShuffle?.let { shuffle -> item(key = "shuffle") { ShufflePill(shuffling, shuffle) } }
                    if (moods.isNotEmpty()) item(key = "moods") { MoodChips(moods, onMood) }
                }
                if (recent.isNotEmpty() && recentAfter < 0) item(key = "recent-sources") { recentShelf() }
                itemsIndexed(personal, key = { _, row -> row::class.simpleName.orEmpty() }) { index, row ->
                    val title = when (row) {
                        is PersonalRow.KeepListening -> stringResource(R.string.home_keep_listening)
                        is PersonalRow.MostPlayed -> stringResource(R.string.home_most_played)
                        is PersonalRow.Forgotten -> stringResource(R.string.home_forgotten)
                        is PersonalRow.Similar -> stringResource(R.string.home_similar, row.artist)
                    }
                    ShelfView(
                        title = title,
                        items = row.songs.map(SearchResult::Track),
                        onSong = onSongs,
                        onOpen = onOpen,
                        menu = { song, _, dismiss -> CommonSongItems(song, dismiss) },
                    )
                    if (index == recentAfter && recent.isNotEmpty()) recentShelf()
                }
                if (releases.isNotEmpty()) {
                    item(key = "releases") {
                        ShelfView(
                            title = stringResource(R.string.home_new_releases),
                            items = releases.map(SearchResult::Group),
                            onSong = onSongs,
                            onOpen = onOpen,
                        )
                    }
                }
                items(shelves.items, key = { "shelf:${it.title}" }) { shelf ->
                    ShelfView(
                        title = shelf.title,
                        items = shelf.items,
                        onSong = onSongs,
                        onOpen = onOpen,
                        menu = { song, _, dismiss -> CommonSongItems(song, dismiss) },
                    )
                }
                when {
                    shelves.loading -> item(key = "loading") {
                        SkeletonShelves()
                    }
                    // A first page that came back empty, with nothing of the user's own above it, is as good as failed.
                    shelves.failed || (shelves.loaded && shelves.items.isEmpty() && personal.isEmpty() && releases.isEmpty() && recent.isEmpty()) -> item(key = "failed") {
                        Column(Modifier.fillMaxWidth().padding(m.gapXl), horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(stringResource(R.string.home_failed))
                            TextButton(onClick = home::refresh) { Text(stringResource(R.string.retry)) }
                        }
                    }
                }
                moreFooter(more)
            }
        }
    }
}

/** "Play something new", under the title: songs new to the user in a random order. It spins while they load. */
@Composable
private fun ShufflePill(shuffling: Boolean, onClick: () -> Unit) {
    val m = HihuTheme.metrics
    Button(
        onClick = onClick,
        enabled = !shuffling,
        modifier = Modifier.padding(start = m.gapXl, end = m.gapXl, bottom = m.gapMd),
    ) {
        when (shuffling) {
            true -> CircularProgressIndicator(Modifier.size(m.iconSm), strokeWidth = m.spinnerStroke)
            false -> Icon(painterResource(Icons.shuffle), contentDescription = null, Modifier.size(m.iconSm))
        }
        ButtonLabel(stringResource(R.string.home_shuffle))
    }
}

/** The shuffle of [ShufflePill] as a bare button by the title, for a short window. */
@Composable
private fun ShuffleIcon(shuffling: Boolean, onClick: () -> Unit) {
    val m = HihuTheme.metrics
    IconButton(onClick = onClick, enabled = !shuffling) {
        when (shuffling) {
            true -> CircularProgressIndicator(Modifier.size(m.iconSm), strokeWidth = m.spinnerStroke)
            false -> Icon(painterResource(Icons.shuffle), stringResource(R.string.home_shuffle), Modifier.size(m.iconMd))
        }
    }
}

/** A row of chips for YouTube Music's moods and genres, each with its own colour; a tap opens it. */
@Composable
private fun MoodChips(moods: List<Mood>, onMood: (Mood) -> Unit) {
    val m = HihuTheme.metrics
    LazyRow(
        contentPadding = PaddingValues(horizontal = m.gapXl),
        horizontalArrangement = Arrangement.spacedBy(m.gapSm),
        modifier = Modifier.padding(bottom = m.gapMd),
    ) {
        items(moods.distinctBy { it.ref }, key = { it.ref }) { mood ->
            AssistChip(
                onClick = { onMood(mood) },
                label = { Text(mood.title, maxLines = 1) },
                leadingIcon = {
                    Box(
                        Modifier
                            .size(m.moodDot)
                            .clip(CircleShape)
                            .background(mood.color?.let { Color(it.toInt()) } ?: MaterialTheme.colorScheme.primary),
                    )
                },
                shape = RoundedCornerShape(m.radiusPill),
            )
        }
    }
}

/** A greeting for the time of day, which Home shows as its title. */
private fun greeting(): Int = when (LocalTime.now().hour) {
    in 4..10 -> R.string.greeting_morning
    in 11..14 -> R.string.greeting_afternoon
    in 15..18 -> R.string.greeting_evening
    else -> R.string.greeting_night
}
