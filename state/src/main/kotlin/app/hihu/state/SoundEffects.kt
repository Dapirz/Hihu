package app.hihu.state

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * What the phone's equalizer offers: its bands by centre frequency, how far a band can go up or
 * down in millibels, and its presets, each with the level it sets every band to.
 */
data class EqualizerInfo(
    val bandsHz: List<Int>,
    val minLevel: Int,
    val maxLevel: Int,
    val presets: List<String>,
    val presetLevels: List<List<Int>>,
)

/**
 * The equalizer as the UI sees it: what the phone's equalizer offers, asked once at start, and the
 * user's choices, kept in [preferences], which the player service follows as it plays.
 */
class SoundEffects(
    private val preferences: Preferences,
    /** Asks the phone what its equalizer offers; null when it has none. Blocks briefly. */
    probe: () -> EqualizerInfo?,
    scope: CoroutineScope,
) {
    private val _info = MutableStateFlow<EqualizerInfo?>(null)

    /** The phone's equalizer, or null until it has been asked, or when the phone has none. */
    val info: StateFlow<EqualizerInfo?> = _info.asStateFlow()

    init {
        scope.launch(Dispatchers.IO) { _info.value = probe() }
    }

    val on: StateFlow<Boolean> = preferences.equalizerOn
    val preset: StateFlow<Int> = preferences.equalizerPreset
    val customLevels: StateFlow<List<Int>> = preferences.equalizerLevels

    fun setOn(value: Boolean) = preferences.setEqualizerOn(value)

    fun usePreset(index: Int) = preferences.setEqualizerPreset(index)

    /**
     * The level each band is at for [preset] and [custom]: a preset's own, or the ones set by hand,
     * flat where none was set.
     */
    fun levels(info: EqualizerInfo, preset: Int, custom: List<Int>): List<Int> =
        info.presetLevels.getOrNull(preset)
            ?: List(info.bandsHz.size) { band -> custom.getOrElse(band) { 0 }.coerceIn(info.minLevel, info.maxLevel) }

    /** Sets [band] to [level] millibels, starting from what the bands are at now; the preset becomes custom. */
    fun setLevel(band: Int, level: Int) {
        val info = _info.value ?: return
        val now = levels(info, preset.value, customLevels.value).toMutableList()
        now[band] = level.coerceIn(info.minLevel, info.maxLevel)
        preferences.setEqualizerLevels(now)
    }

    /** Puts every band back to flat. */
    fun reset() {
        val info = _info.value ?: return
        preferences.setEqualizerLevels(List(info.bandsHz.size) { 0 })
    }
}
