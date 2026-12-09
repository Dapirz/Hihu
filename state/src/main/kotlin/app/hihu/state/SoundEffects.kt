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
 * Where the music comes out: the phone's speaker, a wired or USB headset, or one Bluetooth device.
 * [key] tells outputs apart for the equalizer; [name] is a Bluetooth device's own, null otherwise.
 */
data class AudioOutput(val key: String, val kind: Kind, val name: String?) {
    enum class Kind { Speaker, Wired, Usb, Bluetooth }

    companion object {
        val SPEAKER = AudioOutput("speaker", Kind.Speaker, null)
    }
}

/** One output's equalizer: whether it is on, its preset, and the levels set by hand. */
private data class EqualizerProfile(val on: Boolean, val preset: Int, val levels: List<Int>)

/**
 * The equalizer as the UI sees it: what the phone's equalizer offers, asked once at start, and the
 * user's choices for the output playing now, which the player service follows as it plays. Each
 * output keeps its own choices in [preferences]; one not set yet starts from the choices made
 * before outputs were kept apart.
 */
class SoundEffects(
    private val preferences: Preferences,
    /** Asks the phone what its equalizer offers; null when it has none. Blocks briefly. */
    probe: () -> EqualizerInfo?,
    /** Where the music comes out now. */
    val output: StateFlow<AudioOutput>,
    scope: CoroutineScope,
) {
    private val _info = MutableStateFlow<EqualizerInfo?>(null)

    /** The phone's equalizer, or null until it has been asked, or when the phone has none. */
    val info: StateFlow<EqualizerInfo?> = _info.asStateFlow()

    private var profile = load(output.value.key)
    private val _on = MutableStateFlow(profile.on)
    private val _preset = MutableStateFlow(profile.preset)
    private val _customLevels = MutableStateFlow(profile.levels)

    val on: StateFlow<Boolean> = _on.asStateFlow()
    val preset: StateFlow<Int> = _preset.asStateFlow()
    val customLevels: StateFlow<List<Int>> = _customLevels.asStateFlow()

    init {
        scope.launch(Dispatchers.IO) { _info.value = probe() }
        scope.launch {
            output.collect { show(load(it.key)) }
        }
    }

    fun setOn(value: Boolean) = save(profile.copy(on = value))

    fun usePreset(index: Int) = save(profile.copy(preset = index))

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
        val now = levels(info, profile.preset, profile.levels).toMutableList()
        now[band] = level.coerceIn(info.minLevel, info.maxLevel)
        save(profile.copy(preset = CUSTOM_PRESET, levels = now))
    }

    /** Puts every band back to flat. */
    fun reset() {
        val info = _info.value ?: return
        save(profile.copy(preset = CUSTOM_PRESET, levels = List(info.bandsHz.size) { 0 }))
    }

    /** The choices kept for the output under [key], or the ones from before outputs were kept apart. */
    private fun load(key: String): EqualizerProfile {
        val kept = preferences.equalizerProfile(key)?.split('|')
        if (kept == null || kept.size != 3) {
            return EqualizerProfile(preferences.equalizerOn.value, preferences.equalizerPreset.value, preferences.equalizerLevels.value)
        }
        return EqualizerProfile(
            on = kept[0] == "1",
            preset = kept[1].toIntOrNull() ?: CUSTOM_PRESET,
            levels = kept[2].split(',').mapNotNull(String::toIntOrNull),
        )
    }

    /** Keeps [new] for the output playing now and shows it. */
    private fun save(new: EqualizerProfile) {
        val on = when (new.on) {
            true -> "1"
            false -> "0"
        }
        preferences.setEqualizerProfile(output.value.key, "$on|${new.preset}|${new.levels.joinToString(",")}")
        show(new)
    }

    private fun show(new: EqualizerProfile) {
        profile = new
        _on.value = new.on
        _preset.value = new.preset
        _customLevels.value = new.levels
    }
}
