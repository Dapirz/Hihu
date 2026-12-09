package app.hihu.views.chrome

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.hihu.state.AudioOutput
import app.hihu.state.CUSTOM_PRESET
import app.hihu.state.SoundEffects
import app.hihu.ui.HihuTheme
import app.hihu.views.R
import java.util.Locale
import kotlin.math.roundToInt

/**
 * The phone's equalizer: a switch, its presets, and a slider for each band. Moving a slider makes
 * the preset custom. Shown only when the phone has an equalizer.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EqualizerSheet(effects: SoundEffects, onDismiss: () -> Unit) {
    val m = HihuTheme.metrics
    val info by effects.info.collectAsStateWithLifecycle()
    val on by effects.on.collectAsStateWithLifecycle()
    val preset by effects.preset.collectAsStateWithLifecycle()
    val custom by effects.customLevels.collectAsStateWithLifecycle()
    val output by effects.output.collectAsStateWithLifecycle()
    val eq = info ?: return
    val levels = effects.levels(eq, preset, custom)
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.padding(start = m.gapXl, end = m.gapXl, bottom = m.gapXl)) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Text(
                    stringResource(R.string.equalizer_title),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = effects::reset, enabled = on && levels.any { it != 0 }) { Text(stringResource(R.string.speed_reset)) }
                val label = stringResource(R.string.equalizer_title)
                Switch(checked = on, onCheckedChange = effects::setOn, modifier = Modifier.semantics { contentDescription = label })
            }
            Text(
                outputLine(output),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(bottom = m.gapXs),
            )
            Text(
                stringResource(R.string.equalizer_note),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(
                horizontalArrangement = Arrangement.spacedBy(m.gapSm),
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(vertical = m.gapMd),
            ) {
                FilterChip(
                    selected = preset == CUSTOM_PRESET,
                    enabled = on,
                    onClick = { effects.usePreset(CUSTOM_PRESET) },
                    label = { Text(stringResource(R.string.equalizer_custom)) },
                )
                eq.presets.forEachIndexed { index, name ->
                    FilterChip(selected = preset == index, enabled = on, onClick = { effects.usePreset(index) }, label = { Text(name) })
                }
            }
            eq.bandsHz.forEachIndexed { band, hz ->
                val db = String.format(Locale.getDefault(), "%+.0f dB", levels[band] / MILLIBELS_PER_DB)
                val frequency = when (hz >= HZ_PER_KHZ) {
                    true -> String.format(Locale.getDefault(), "%.0f kHz", hz / HZ_PER_KHZ.toFloat())
                    false -> "$hz Hz"
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(frequency, style = MaterialTheme.typography.labelLarge, modifier = Modifier.width(m.eqLabel))
                    Slider(
                        value = levels[band].toFloat(),
                        onValueChange = { effects.setLevel(band, (it / MILLIBELS_PER_DB).roundToInt() * MILLIBELS_PER_DB.toInt()) },
                        valueRange = eq.minLevel.toFloat()..eq.maxLevel.toFloat(),
                        enabled = on,
                        modifier = Modifier.weight(1f).semantics {
                            contentDescription = frequency
                            stateDescription = db
                        },
                    )
                    Text(db, style = MaterialTheme.typography.labelLarge, modifier = Modifier.width(m.eqLabel).padding(start = m.gapSm))
                }
            }
        }
    }
}

/** Which output the settings shown are for, by its own name when it is a Bluetooth device. */
@Composable
private fun outputLine(output: AudioOutput): String = when (output.kind) {
    AudioOutput.Kind.Speaker -> stringResource(R.string.equalizer_for_speaker)
    AudioOutput.Kind.Wired -> stringResource(R.string.equalizer_for_wired)
    AudioOutput.Kind.Usb -> stringResource(R.string.equalizer_for_usb)
    AudioOutput.Kind.Bluetooth -> when (val name = output.name) {
        null -> stringResource(R.string.equalizer_for_bluetooth)
        else -> stringResource(R.string.equalizer_for_named, name)
    }
}

private const val MILLIBELS_PER_DB = 100f
private const val HZ_PER_KHZ = 1000
