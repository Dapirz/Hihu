package app.hihu.views.shared

import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.wrapContentHeight
import app.hihu.ui.DarkSystemBars
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import app.hihu.ui.HihuTheme

/** A cover that stays solid down to about two thirds, then fades into what is below it. */
val COVER_FADE = arrayOf(0f to Color.Black, 0.62f to Color.Black, 1f to Color.Transparent)

/** Fades what this draws, from solid at the top to clear at the bottom, as [COVER_FADE] says. */
fun Modifier.fadeToBottom(): Modifier = this
    .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
    .drawWithContent {
        drawContent()
        drawRect(Brush.verticalGradient(*COVER_FADE), blendMode = BlendMode.DstIn)
    }

/**
 * The top of an album, artist or playlist page: its cover across the whole width from the very
 * top of the screen, fading into the page, with the title and [subtitle] over the faded part and
 * a row of [buttons] under it. A tall cover is cut to [HihuTheme.metrics]' header height.
 */
@Composable
fun CoverHeader(artworkUri: String?, title: String, subtitle: String?, buttons: @Composable RowScope.() -> Unit) {
    // Light icons over the cover whatever the theme; the theme's own once the header scrolls away.
    DarkSystemBars()
    val m = HihuTheme.metrics
    Column(Modifier.fillMaxWidth()) {
        BoxWithConstraints(Modifier.fillMaxWidth().height(m.collectionHeader).clipToBounds()) {
            val width = maxWidth
            // A square cover taller than the header shows the strip around its upper third, where
            // faces sit more often than in the middle: on a wide window the middle is a chin.
            val shift = (maxHeight / 2 - width * FACE_LINE).coerceIn(minOf(maxHeight - width, m.none), m.none)
            Box(Modifier.matchParentSize().fadeToBottom()) {
                Box(Modifier.wrapContentHeight(Alignment.Top, unbounded = true).offset(y = shift)) {
                    Artwork(artworkUri, width, radius = m.none)
                }
            }
            // A shade under the status bar, so its icons show on a light cover.
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(m.headerScrim)
                    .background(Brush.verticalGradient(listOf(Color.Black.copy(alpha = SCRIM_ALPHA), Color.Transparent))),
            )
            Column(Modifier.align(Alignment.BottomStart).padding(horizontal = m.gapXl)) {
                Text(
                    title,
                    style = MaterialTheme.typography.headlineMedium,
                    fontWeight = FontWeight.Bold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                subtitle?.let {
                    Text(
                        it,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = m.gapXs),
                    )
                }
            }
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(m.gapMd),
            modifier = Modifier.fillMaxWidth().padding(horizontal = m.gapXl, vertical = m.gapLg),
            content = buttons,
        )
    }
}

/** A button floating over a cover, on a dim circle so it shows on any picture. */
@Composable
fun FloatingIconButton(icon: Int, label: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val m = HihuTheme.metrics
    IconButton(
        onClick = onClick,
        colors = IconButtonDefaults.iconButtonColors(containerColor = Color.Black.copy(alpha = SCRIM_ALPHA), contentColor = Color.White),
        modifier = modifier.size(m.playerTopButton).clip(CircleShape),
    ) {
        Icon(painterResource(icon), label, Modifier.size(m.iconMd))
    }
}

private const val SCRIM_ALPHA = 0.4f

/** How far down a cover, as a share of its height, the header's view of it is centred. */
private const val FACE_LINE = 0.3f
