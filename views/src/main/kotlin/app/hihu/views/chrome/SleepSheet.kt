package app.hihu.views.chrome

import android.os.SystemClock
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Slider
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import kotlin.math.roundToInt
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
 * Picks when the music pauses: after a number of minutes, one of a few or any length set on a
 * slider, at the end of the song, or, given [onEndOfChapter] for a track with chapters, at the
 * end of the chapter playing. While a timer runs, it shows the time left and a button to turn it off.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SleepSheet(timer: SleepTimer, onEndOfChapter: (() -> Unit)?, onDismiss: () -> Unit) {
    val m = HihuTheme.metrics
    val endsAt by timer.endsAt.collectAsStateWithLifecycle()
    val atEnd by timer.atEndOfSong.collectAsStateWithLifecycle()
    val atChapterEnd = timer.atChapterEnd.collectAsStateWithLifecycle().value != null
    var custom by rememberSaveable { mutableStateOf(false) }
    var customMinutes by rememberSaveable { mutableFloatStateOf(CUSTOM_DEFAULT.toFloat()) }
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.padding(start = m.gapXl, end = m.gapXl, bottom = m.gapXl)) {
            Text(stringResource(R.string.sleep_title), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            val status = when {
                atEnd -> stringResource(R.string.sleep_at_end_on)
                atChapterEnd -> stringResource(R.string.sleep_at_chapter_end_on)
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
                if (onEndOfChapter != null || atChapterEnd) FilterChip(
                    selected = atChapterEnd,
                    onClick = {
                        onEndOfChapter?.invoke()
                        onDismiss()
                    },
                    label = { Text(stringResource(R.string.sleep_at_chapter_end)) },
                )
                FilterChip(
                    selected = custom,
                    onClick = { custom = !custom },
                    label = { Text(stringResource(R.string.sleep_custom)) },
                )
            }
            if (custom) {
                val minutes = customMinutes.roundToInt()
                val length = pluralStringResource(R.plurals.sleep_minutes, minutes, minutes)
                val lengthLabel = stringResource(R.string.sleep_custom_length)
                Text(
                    length,
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.padding(top = m.gapLg),
                )
                Slider(
                    value = customMinutes,
                    onValueChange = { customMinutes = it },
                    valueRange = CUSTOM_MIN.toFloat()..CUSTOM_MAX.toFloat(),
                    steps = (CUSTOM_MAX - CUSTOM_MIN) / CUSTOM_STEP - 1,
                    modifier = Modifier.fillMaxWidth().semantics {
                        contentDescription = lengthLabel
                        stateDescription = length
                    },
                )
                Button(
                    onClick = {
                        timer.start(minutes)
                        onDismiss()
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text(stringResource(R.string.sleep_start)) }
            }
            if (atEnd || atChapterEnd || endsAt != null) {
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
    return when (seconds >= HOUR_S) {
        true -> "%d:%02d:%02d".format(seconds / HOUR_S, seconds % HOUR_S / 60, seconds % 60)
        false -> "%d:%02d".format(seconds / 60, seconds % 60)
    }
}

private val SLEEP_MINUTES = listOf(15, 30, 45, 60)
private const val SECOND_MS = 1000L
private const val HOUR_S = 3600L

// The slider's range for a timer of any length, in minutes, and where it starts.
private const val CUSTOM_MIN = 5
private const val CUSTOM_MAX = 180
private const val CUSTOM_STEP = 5
private const val CUSTOM_DEFAULT = 90
