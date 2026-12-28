package app.hihu

import android.media.audiofx.Equalizer
import app.hihu.state.EqualizerInfo
import app.hihu.state.Log

/** What the phone's equalizer offers, read from one made and let go at once. */
internal fun readEqualizer(sessionId: Int): EqualizerInfo {
    val eq = Equalizer(0, sessionId)
    try {
        val bands = eq.numberOfBands.toInt()
        val (min, max) = eq.bandLevelRange.let { it[0].toInt() to it[1].toInt() }
        val presets = (0 until eq.numberOfPresets).map { eq.getPresetName(it.toShort()) }
        // Each preset's levels, read by trying it on the equalizer, which stays off meanwhile.
        val levels = presets.indices.map { preset ->
            eq.usePreset(preset.toShort())
            (0 until bands).map { band -> eq.getBandLevel(band.toShort()).toInt() }
        }
        return EqualizerInfo(
            bandsHz = (0 until bands).map { band -> eq.getCenterFreq(band.toShort()) / MILLIHERTZ },
            minLevel = min,
            maxLevel = max,
            presets = presets,
            presetLevels = levels,
        )
    } finally {
        eq.release()
    }
}

private const val MILLIHERTZ = 1000

/**
 * What the phone's equalizer offers, read on an audio session of its own, or null when it has
 * none. Blocks briefly, so off the main thread.
 */
internal fun android.content.Context.probeEqualizer(): EqualizerInfo? {
    val audio = getSystemService(android.media.AudioManager::class.java)
    return runCatching { readEqualizer(audio.generateAudioSessionId()) }.getOrElse {
        Log.w("Hihu", "playback: no equalizer on this phone", it)
        null
    }
}
