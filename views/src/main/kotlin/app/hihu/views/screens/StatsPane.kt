package app.hihu.views.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.hihu.state.Listening
import app.hihu.state.ListeningStats
import app.hihu.state.Playback
import app.hihu.state.StatsPeriod
import app.hihu.ui.HihuTheme
import app.hihu.views.R
import app.hihu.views.shared.Artwork

/**
 * The listening statistics: the streak of days with music, the time listened in the chosen
 * period, and the songs and artists heard longest. A song in the list plays from there on.
 */
@Composable
fun StatsPane(listening: Listening, playback: Playback, padding: PaddingValues) {
    val m = HihuTheme.metrics
    var period by rememberSaveable { mutableStateOf(StatsPeriod.Week) }
    // Read anew each time the pane shows or the period changes, so it is never behind.
    LaunchedEffect(period) { listening.load(period) }
    val stats by listening.stats.collectAsStateWithLifecycle()
    val shown = stats?.takeIf { it.period == period }

    LazyColumn(contentPadding = padding) {
        item {
            Row(
                horizontalArrangement = Arrangement.spacedBy(m.gapSm),
                modifier = Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = m.gapLg, vertical = m.gapMd),
            ) {
                StatsPeriod.entries.forEach { option ->
                    FilterChip(
                        selected = option == period,
                        onClick = { period = option },
                        label = { Text(stringResource(option.label)) },
                        shape = RoundedCornerShape(m.radiusPill),
                    )
                }
            }
        }
        if (shown != null) {
            item { Streak(shown) }
            item { TimeListened(shown) }
            if (shown.songs.isEmpty()) {
                item {
                    Text(
                        // Music from before the period is still counted; only this stretch has none.
                        stringResource(
                            when (shown.period) {
                                StatsPeriod.All -> R.string.stats_empty
                                else -> R.string.stats_period_empty
                            },
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = m.gapLg, vertical = m.gapMd),
                    )
                }
            } else {
                item { Heading(R.string.stats_top_songs) }
                itemsIndexed(shown.songs, key = { _, (song, _) -> "song:${song.id}" }) { index, (song, ms) ->
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { playback.play(shown.songs.map { it.first }, index) }
                            .padding(horizontal = m.gapLg, vertical = m.gapSm),
                    ) {
                        Text(
                            "${index + 1}",
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.width(m.rankWidth),
                        )
                        Artwork(song.artworkUri, m.rowArtwork)
                        Column(Modifier.weight(1f).padding(horizontal = m.gapMd)) {
                            Text(song.title, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(
                                song.artist ?: stringResource(R.string.unknown_artist),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Text(duration(ms), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                item { Heading(R.string.stats_top_artists) }
                val most = shown.artists.firstOrNull()?.second ?: 1L
                itemsIndexed(shown.artists, key = { _, (name, _) -> "artist:$name" }) { _, (name, ms) ->
                    Column(Modifier.padding(horizontal = m.gapLg, vertical = m.gapSm)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                            Text(duration(ms), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        // A bar as long as this artist's time against the first's.
                        Box(
                            Modifier
                                .padding(top = m.gapXs)
                                .fillMaxWidth()
                                .height(m.gapXs)
                                .clip(RoundedCornerShape(m.radiusPill))
                                .background(MaterialTheme.colorScheme.surfaceContainerHighest),
                        ) {
                            Box(
                                Modifier
                                    .fillMaxWidth((ms.toFloat() / most).coerceIn(0f, 1f))
                                    .fillMaxHeight()
                                    .background(MaterialTheme.colorScheme.primary),
                            )
                        }
                    }
                }
            }
            item {
                Text(
                    stringResource(R.string.stats_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = m.gapLg, vertical = m.gapLg),
                )
            }
        }
    }
}

/** The streak, large, with the longest one and a nudge when today still has no music. */
@Composable
private fun Streak(stats: ListeningStats) {
    val m = HihuTheme.metrics
    Surface(
        color = MaterialTheme.colorScheme.primaryContainer,
        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
        shape = RoundedCornerShape(m.radiusLg),
        modifier = Modifier.fillMaxWidth().padding(horizontal = m.gapLg),
    ) {
        Column(Modifier.padding(m.gapLg)) {
            Text(
                when (stats.streak > 0) {
                    true -> pluralStringResource(R.plurals.stats_streak, stats.streak, stats.streak)
                    false -> stringResource(R.string.stats_streak_none)
                },
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
            )
            Text(
                pluralStringResource(R.plurals.stats_longest, stats.longestStreak, stats.longestStreak),
                style = MaterialTheme.typography.bodyMedium,
            )
            if (stats.streak > 0 && !stats.listenedToday) {
                Text(stringResource(R.string.stats_streak_today), style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

/** The time listened in the period, and on how many days. */
@Composable
private fun TimeListened(stats: ListeningStats) {
    val m = HihuTheme.metrics
    Column(Modifier.padding(horizontal = m.gapLg, vertical = m.gapMd)) {
        Text(stringResource(R.string.stats_time), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(duration(stats.totalMs), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        Text(pluralStringResource(R.plurals.stats_days, stats.days, stats.days), style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun Heading(title: Int) {
    val m = HihuTheme.metrics
    Text(
        stringResource(title),
        style = MaterialTheme.typography.titleMedium,
        fontWeight = FontWeight.Bold,
        modifier = Modifier.padding(start = m.gapLg, end = m.gapLg, top = m.gapLg, bottom = m.gapXs),
    )
}

/** A time listened as hours and minutes, minutes alone under an hour, or "under a minute". */
@Composable
private fun duration(ms: Long): String {
    val minutes = ms / MS_PER_MINUTE
    return when {
        // A song heard for seconds still shows it was heard.
        ms > 0 && minutes == 0L -> stringResource(R.string.stats_under_minute)
        minutes >= MINUTES_PER_HOUR -> stringResource(R.string.stats_hours, minutes / MINUTES_PER_HOUR, minutes % MINUTES_PER_HOUR)
        else -> stringResource(R.string.stats_minutes, minutes)
    }
}

private val StatsPeriod.label: Int
    get() = when (this) {
        StatsPeriod.Week -> R.string.stats_week
        StatsPeriod.Month -> R.string.stats_month
        StatsPeriod.Year -> R.string.stats_year
        StatsPeriod.All -> R.string.stats_all
    }

private const val MS_PER_MINUTE = 60_000L
private const val MINUTES_PER_HOUR = 60L
