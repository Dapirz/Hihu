package app.hihu.views.chrome

import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import app.hihu.state.NowPlaying
import app.hihu.ui.HihuTheme
import app.hihu.ui.Icons
import app.hihu.views.R
import app.hihu.views.shared.Artwork
import app.hihu.views.shared.nowPlayingCover
import app.hihu.views.shared.rememberCoverColors
import app.hihu.views.shared.swipeToSkip
import app.hihu.views.shared.troubleMessage

/**
 * The floating pill above the bottom edge while something is loaded, tinted by the cover, with a
 * thin line along its bottom for how far the song has played. Tapping it opens the full player;
 * swiping it left plays the next song and right the previous one.
 */
@Composable
fun MiniPlayer(
    now: NowPlaying,
    onOpen: () -> Unit,
    onToggle: () -> Unit,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    /** The share of the song played, read only where the line is drawn, so a tick redraws just it. */
    played: () -> Float,
    modifier: Modifier = Modifier,
) {
    val m = HihuTheme.metrics
    val colors = rememberCoverColors(now.artworkUri)
    val openLabel = stringResource(R.string.open_player)
    val buttons = IconButtonDefaults.iconButtonColors(
        contentColor = colors.content,
        disabledContentColor = colors.contentMuted,
    )
    Surface(
        color = colors.tint,
        contentColor = colors.content,
        shape = RoundedCornerShape(m.radiusPill),
        shadowElevation = m.navShadow,
        modifier = modifier.swipeToSkip(now, onPrevious, onNext),
    ) {
        Box {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(m.miniHeight)
                    .clickable(onClick = onOpen)
                    .semantics { onClick(label = openLabel) { onOpen(); true } }
                    .padding(start = m.gapMd, end = m.gapXs),
            ) {
                Artwork(now.artworkUri, m.miniArtwork, Modifier.nowPlayingCover(), radius = m.miniArtwork / 2)
                Column(modifier = Modifier.weight(1f).padding(horizontal = m.gapMd)) {
                    // A title too long for the bar runs across it a few times while the song plays,
                    // with a rest between passes, then stands still: a title running all the time
                    // redraws the screen at its full rate. Paused, it stands still, cut off at the end.
                    // Keyed by the title, so the next song runs again.
                    key(now.title) {
                        Text(
                            now.title,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = when (now.isPlaying) {
                                true -> TextOverflow.Clip
                                false -> TextOverflow.Ellipsis
                            },
                            modifier = when (now.isPlaying) {
                                true -> Modifier.basicMarquee(
                                    iterations = MARQUEE_PASSES,
                                    initialDelayMillis = MARQUEE_DELAY_MS,
                                    repeatDelayMillis = MARQUEE_DELAY_MS,
                                )
                                false -> Modifier
                            },
                        )
                    }
                    // With the song not loading, what goes on stands where the artist does. Too long
                    // for the bar, it runs across it like a title, and a screen reader says it.
                    val trouble = troubleMessage(now.trouble)
                    Text(
                        trouble ?: now.artist ?: stringResource(R.string.unknown_artist),
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.contentMuted,
                        maxLines = 1,
                        overflow = when (trouble) {
                            null -> TextOverflow.Ellipsis
                            else -> TextOverflow.Clip
                        },
                        modifier = when (trouble) {
                            null -> Modifier
                            else -> Modifier
                                .semantics { liveRegion = LiveRegionMode.Polite }
                                .basicMarquee(
                                    iterations = MESSAGE_PASSES,
                                    initialDelayMillis = MARQUEE_DELAY_MS,
                                    repeatDelayMillis = MARQUEE_DELAY_MS,
                                )
                        },
                    )
                }
                IconButton(onClick = onPrevious, enabled = now.hasPrevious, colors = buttons) {
                    Icon(painterResource(Icons.previous), stringResource(R.string.previous), Modifier.size(m.iconMd))
                }
                // Play stands out as a filled circle in the cover's own text colour.
                FilledIconButton(
                    onClick = onToggle,
                    colors = IconButtonDefaults.filledIconButtonColors(containerColor = colors.content, contentColor = colors.tint),
                    modifier = Modifier.size(m.roundButton),
                ) {
                    val (icon, label) = when (now.showsPause) {
                        true -> Icons.pause to R.string.pause
                        false -> Icons.play to R.string.play
                    }
                    Icon(painterResource(icon), stringResource(label), Modifier.size(m.iconLg))
                }
                IconButton(onClick = onNext, enabled = now.hasNext, colors = buttons) {
                    Icon(painterResource(Icons.next), stringResource(R.string.next), Modifier.size(m.iconMd))
                }
            }
            // Inset by the corner radius and lifted off the edge, so the line sits inside the pill.
            Box(
                Modifier
                    .align(Alignment.BottomStart)
                    .padding(start = m.radiusPill, end = m.radiusPill, bottom = m.gapXs)
                    .fillMaxWidth()
                    .height(m.miniProgress)
                    .background(colors.contentMuted.copy(alpha = TRACK_ALPHA)),
            ) {
                Box(
                    Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            scaleX = played()
                            transformOrigin = TransformOrigin(0f, 0.5f)
                        }
                        .background(colors.content),
                )
            }
        }
    }
}

private const val TRACK_ALPHA = 0.3f

/** How long a long title rests before it runs, and between runs. */
private const val MARQUEE_DELAY_MS = 3_000

/** How many times a long title runs across the bar for each song. */
private const val MARQUEE_PASSES = 2

/** How many times a message about a song not loading runs across the bar. */
private const val MESSAGE_PASSES = 3
