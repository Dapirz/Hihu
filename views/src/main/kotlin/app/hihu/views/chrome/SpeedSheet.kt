package app.hihu.views.chrome

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.hihu.state.Preferences
import app.hihu.ui.HihuTheme
import app.hihu.views.R
import java.util.Locale
import kotlin.math.roundToInt

/**
 * How fast songs play and how high they sound, each on its own slider, kept for every song until
 * changed back. Reset puts both back as recorded.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SpeedSheet(preferences: Preferences, onDismiss: () -> Unit) {
    val m = HihuTheme.metrics
    val speed by preferences.speed.collectAsStateWithLifecycle()
    val semitones by preferences.semitones.collectAsStateWithLifecycle()
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.padding(start = m.gapXl, end = m.gapXl, bottom = m.gapXl)) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Text(
                    stringResource(R.string.speed_title),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f),
                )
                TextButton(
                    onClick = {
                        preferences.setSpeed(NORMAL_SPEED)
                        preferences.setSemitones(0)
                    },
                    enabled = speed != NORMAL_SPEED || semitones != 0,
                ) { Text(stringResource(R.string.speed_reset)) }
            }
            val speedText = stringResource(R.string.speed_value, String.format(Locale.getDefault(), "%.2f", speed))
            Text(
                stringResource(R.string.speed_label, speedText),
                style = MaterialTheme.typography.bodyLarge,
                modifier = Modifier.padding(top = m.gapMd),
            )
            Slider(
                value = speed,
                // Steps of 0.05 from half speed to double.
                onValueChange = { preferences.setSpeed((it * STEPS_PER_UNIT).roundToInt() / STEPS_PER_UNIT) },
                valueRange = MIN_SPEED..MAX_SPEED,
                steps = ((MAX_SPEED - MIN_SPEED) * STEPS_PER_UNIT).roundToInt() - 1,
                modifier = Modifier.semantics { stateDescription = speedText },
            )
            val pitchText = when {
                semitones > 0 -> "+$semitones"
                else -> "$semitones"
            }
            Text(
                stringResource(R.string.pitch_label, pitchText),
                style = MaterialTheme.typography.bodyLarge,
                modifier = Modifier.padding(top = m.gapMd),
            )
            Slider(
                value = semitones.toFloat(),
                onValueChange = { preferences.setSemitones(it.roundToInt()) },
                valueRange = -MAX_SEMITONES.toFloat()..MAX_SEMITONES.toFloat(),
                steps = MAX_SEMITONES * 2 - 1,
                modifier = Modifier.semantics { stateDescription = pitchText },
            )
            Text(
                stringResource(R.string.speed_note),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

private const val NORMAL_SPEED = 1f
private const val MIN_SPEED = 0.5f
private const val MAX_SPEED = 2f
private const val STEPS_PER_UNIT = 20f
private const val MAX_SEMITONES = 12
