package app.hihu.views.shared

import androidx.compose.animation.core.animate
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import app.hihu.state.NowPlaying
import app.hihu.ui.HihuTheme
import app.hihu.ui.Motion
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.abs

/**
 * Follows a sideways drag, and skips when let go far enough: to the left for the next song, to
 * the right for the previous, when there is one. The old song slides off that side, fading, and the
 * new one in from the other; a drag too short springs back.
 */
@Composable
fun Modifier.swipeToSkip(now: NowPlaying, onPrevious: () -> Unit, onNext: () -> Unit): Modifier {
    val m = HihuTheme.metrics
    val current by rememberUpdatedState(now)
    val next by rememberUpdatedState(onNext)
    val previous by rememberUpdatedState(onPrevious)
    val scope = rememberCoroutineScope()
    var shift by remember { mutableFloatStateOf(0f) }
    return this
        // Outside the layer that moves: the next drag would else miss a view still sliding, and
        // touch what is behind it.
        .pointerInput(Unit) {
            val limit = m.swipeDistance.toPx()
            val tracker = VelocityTracker()
            var moving: Job? = null
            var dragged = 0f
            suspend fun back(speed: Float = 0f) = animate(shift, 0f, speed, Motion.settle(Motion.PIXEL)) { value, _ -> shift = value }
            detectHorizontalDragGestures(
                onDragStart = {
                    moving?.cancel()
                    tracker.resetTracking()
                    dragged = 0f
                },
                onDragEnd = {
                    val speed = tracker.calculateVelocity().x
                    // By this drag alone: one that catches the view still sliding off from the last
                    // skip would else skip again however short it is.
                    val side = when {
                        dragged < -limit && current.hasNext -> -1
                        dragged > limit && current.hasPrevious -> 1
                        else -> 0
                    }
                    moving = scope.launch {
                        if (side != 0) {
                            val away = size.width.toFloat()
                            try {
                                // Stops short of the end, where it is faded out: the song waits for it.
                                animate(shift, side * away, speed, Motion.move(away * NEARLY)) { value, _ -> shift = value }
                            } finally {
                                // Skips also when the next drag comes before the slide is over.
                                if (side < 0) next() else previous()
                            }
                            shift = -side * away
                            back()
                        } else {
                            back(speed)
                        }
                    }
                },
                onDragCancel = { moving = scope.launch { back() } },
            ) { change, dx ->
                shift += dx
                dragged += dx
                tracker.addPosition(change.uptimeMillis, Offset(dragged, 0f))
            }
        }
        .graphicsLayer {
            translationX = shift
            // Gone by the time it changes sides, also where it does not reach the edge of the screen.
            alpha = 1f - (abs(shift) / size.width).coerceIn(0f, 1f)
        }
}

/** How near the end of its slide, as a share of the way, a song counts as gone. */
private const val NEARLY = 0.03f
