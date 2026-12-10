package app.hihu.views.chrome

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import app.hihu.music.Chapter
import app.hihu.ui.HihuTheme
import app.hihu.views.R
import app.hihu.views.shared.formatDuration

/**
 * Lists the chapters of the track playing, with where each starts; the one playing ([current])
 * is marked and scrolled to. Tapping one jumps there through [onSeek].
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChaptersSheet(chapters: List<Chapter>, current: Int, onSeek: (Long) -> Unit, onDismiss: () -> Unit) {
    val m = HihuTheme.metrics
    val list = rememberLazyListState(initialFirstVisibleItemIndex = (current - 1).coerceAtLeast(0))
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.padding(bottom = m.gapXl)) {
            Text(
                stringResource(R.string.chapters_title),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(horizontal = m.gapXl).padding(bottom = m.gapSm),
            )
            LazyColumn(state = list) {
                itemsIndexed(chapters, key = { _, chapter -> chapter.startMs }) { index, chapter ->
                    val playing = index == current
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = m.gapMd)
                            .background(
                                if (playing) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent,
                                RoundedCornerShape(m.radiusMd),
                            )
                            .clickable {
                                onSeek(chapter.startMs)
                                onDismiss()
                            }
                            .semantics { selected = playing }
                            .padding(horizontal = m.gapMd, vertical = m.gapMd),
                    ) {
                        Text(
                            formatDuration(chapter.startMs),
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.widthIn(min = m.chapterTime).padding(end = m.gapMd),
                        )
                        Text(
                            chapter.title,
                            style = MaterialTheme.typography.bodyLarge,
                            fontWeight = if (playing) FontWeight.Bold else FontWeight.Normal,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}
