package app.hihu.ui

import android.graphics.Bitmap
import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import android.graphics.Color as AndroidColor

/**
 * The colours of surfaces that take their tint from the cover: the mini player and the full
 * player. They are always dark with light content, in both themes, like most music players.
 */
@Immutable
data class CoverColors(
    /** The cover's colour, darkened enough for light text on it. */
    val tint: Color,
    /** The near-black the full player's gradient starts from. */
    val base: Color = Base,
    val content: Color = Content,
    val contentMuted: Color = ContentMuted,
) {
    companion object {
        private val Base = Color(0xFF0B0B0D)
        private val Content = Color(0xFFF4F4F6)
        private val ContentMuted = Color(0xB3F4F4F6)

        /** Used while a cover is still loading or when the song has none. */
        val Neutral = CoverColors(tint = Color(0xFF26262B))

        /** Builds the colours from a cover's dominant colour, as returned by [dominantColor]. */
        fun from(argb: Int): CoverColors {
            val hsv = FloatArray(3)
            AndroidColor.colorToHSV(argb, hsv)
            hsv[1] = hsv[1].coerceAtMost(MAX_SATURATION)
            hsv[2] = TINT_VALUE
            return CoverColors(tint = Color(AndroidColor.HSVToColor(hsv)))
        }

        private const val MAX_SATURATION = 0.75f
        private const val TINT_VALUE = 0.30f
    }
}

/**
 * The colour that defines [bitmap]: its pixels are sorted by hue into [HUES] groups, weighted by
 * saturation and brightness, and the strongest group with its two neighbours is averaged. So a
 * cover half red and half blue gives one of them, never a purple it does not have. A cover with
 * almost no colour gives the average of all of it, a grey. Reads a [SAMPLE]×[SAMPLE] copy, so it
 * is cheap enough to run once per song.
 */
fun dominantColor(bitmap: Bitmap): Int {
    val source = when (bitmap.config == Bitmap.Config.HARDWARE) {
        // A copy can fail for lack of memory; scaling the hardware bitmap itself still works, slower.
        true -> bitmap.copy(Bitmap.Config.ARGB_8888, false) ?: bitmap
        false -> bitmap
    }
    val small = Bitmap.createScaledBitmap(source, SAMPLE, SAMPLE, true)
    val pixels = IntArray(SAMPLE * SAMPLE)
    small.getPixels(pixels, 0, SAMPLE, 0, 0, SAMPLE, SAMPLE)
    val hsv = FloatArray(3)
    // Per hue group: its weight and its weighted red, green and blue; the whole cover's too.
    val groups = Array(HUES) { DoubleArray(4) }
    val all = DoubleArray(4)
    for (pixel in pixels) {
        AndroidColor.colorToHSV(pixel, hsv)
        val w = (hsv[1] * hsv[2]).toDouble()
        add(all, pixel, w + FLOOR_WEIGHT)
        if (hsv[1] < MIN_SATURATION || hsv[2] < MIN_VALUE) continue
        add(groups[(hsv[0] / 360f * HUES).toInt().coerceIn(0, HUES - 1)], pixel, w)
    }
    val strongest = (0 until HUES).maxBy { i -> (-1..1).sumOf { groups[(i + it + HUES) % HUES][0] } }
    val picked = DoubleArray(4)
    for (d in -1..1) groups[(strongest + d + HUES) % HUES].forEachIndexed { k, v -> picked[k] += v }
    // Too little colour to speak of: the cover is grey, and its average says so.
    val chosen = when (picked[0] < pixels.size * MIN_COLOURFUL) {
        true -> all
        false -> picked
    }
    val (weight, r, g, b) = chosen.toList()
    return Color((r / weight / 255).toFloat(), (g / weight / 255).toFloat(), (b / weight / 255).toFloat()).toArgb()
}

/** Adds [pixel] at weight [w] to [sum]: its weight, then its weighted red, green and blue. */
private fun add(sum: DoubleArray, pixel: Int, w: Double) {
    sum[0] += w
    sum[1] += AndroidColor.red(pixel) * w
    sum[2] += AndroidColor.green(pixel) * w
    sum[3] += AndroidColor.blue(pixel) * w
}

private const val SAMPLE = 24
private const val HUES = 36
private const val FLOOR_WEIGHT = 0.02

/** Pixels paler or darker than these carry no hue worth counting. */
private const val MIN_SATURATION = 0.15f
private const val MIN_VALUE = 0.15f

/** The share of the cover's weight, per pixel, below which its colour is too faint to pick. */
private const val MIN_COLOURFUL = 0.03
