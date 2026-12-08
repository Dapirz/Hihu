package app.hihu.views.chrome

import android.os.SystemClock
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.hihu.state.SleepTimer
import app.hihu.ui.HihuTheme
import app.hihu.views.R
import kotlinx.coroutines.delay

/**
 * Picks when the music pauses: after a number of minutes, or at the end of the song. While a
 * timer runs, it shows the time left and a button to turn it off.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SleepSheet(timer: SleepTimer, onDismiss: () -> Unit) {
    val m = HihuTheme.metrics
    val endsAt by timer.endsAt.collectAsStateWithLifecycle()
    val atEnd by timer.atEndOfSong.collectAsStateWithLifecycle()
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.padding(start = m.gapXl, end = m.gapXl, bottom = m.gapXl)) {
            Text(stringResource(R.string.sleep_title), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            val status = when {
                atEnd -> stringResource(R.string.sleep_at_end_on)
                endsAt != null -> stringResource(R.string.sleep_left, timeLeft(endsAt ?: 0L))
                else -> stringResource(R.string.sleep_off)
            }
            Text(
                status,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = m.gapXs, bottom = m.gapMd),
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(m.gapSm), verticalArrangement = Arrangement.spacedBy(m.gapSm)) {
                SLEEP_MINUTES.forEach { minutes ->
                    FilterChip(
                        selected = false,
                        onClick = {
                            timer.start(minutes)
                            onDismiss()
                        },
                        label = { Text(pluralStringResource(R.plurals.sleep_minutes, minutes, minutes)) },
                    )
                }
                FilterChip(
                    selected = atEnd,
                    onClick = {
                        timer.endOfSong()
                        onDismiss()
                    },
                    label = { Text(stringResource(R.string.sleep_at_end)) },
                )
            }
            if (atEnd || endsAt != null) {
                OutlinedButton(
                    onClick = {
                        timer.cancel()
                        onDismiss()
                    },
                    modifier = Modifier.fillMaxWidth().padding(top = m.gapLg),
                ) { Text(stringResource(R.string.sleep_cancel)) }
            }
        }
    }
}

/** The time left until [endsAt], as m:ss, counting down while it shows. */
@Composable
private fun timeLeft(endsAt: Long): String {
    var now by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    LaunchedEffect(endsAt) {
        while (true) {
            now = SystemClock.elapsedRealtime()
            delay(SECOND_MS)
        }
    }
    val seconds = ((endsAt - now).coerceAtLeast(0L) + SECOND_MS - 1) / SECOND_MS
    return "%d:%02d".format(seconds / 60, seconds % 60)
}

private val SLEEP_MINUTES = listOf(15, 30, 45, 60)
private const val SECOND_MS = 1000L
