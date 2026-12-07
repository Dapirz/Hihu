package app.hihu.ui

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext

/**
 * The colour families the theme can be built from: the wallpaper's on Android 12 and newer, or
 * one of a few fixed seeds.
 */
enum class ThemeColors(internal val seed: Color?) {
    Wallpaper(null),
    Violet(Color(0xFF7C5CFF)),
    Blue(Color(0xFF2F6FED)),
    Teal(Color(0xFF00897B)),
    Green(Color(0xFF3F8F3A)),
    Rose(Color(0xFFD9487A)),
    Amber(Color(0xFFE08A00)),
    ;

    /** The colour a picker shows for this family; for the wallpaper, its current primary. */
    @Composable
    fun swatch(): Color {
        seed?.let { return it }
        if (!wallpaperAvailable) return Violet.seed!!
        // The primary the app itself uses in the theme showing now, light or dark.
        val context = LocalContext.current
        val dark = MaterialTheme.colorScheme.background.luminance() < HALF
        return remember(context, dark) {
            when (dark) {
                true -> dynamicDarkColorScheme(context).primary
                false -> dynamicLightColorScheme(context).primary
            }
        }
    }

    companion object {
        /** Wallpaper colours exist from Android 12; below that the picker leaves them out. */
        val wallpaperAvailable: Boolean get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S

        /** The families this device can use, in picker order. */
        val available: List<ThemeColors> get() = entries.filter { it != Wallpaper || wallpaperAvailable }
    }
}

/**
 * Material 3 in the chosen [colors]. [dark] forces light or dark; null follows the system.
 * [black] turns the dark theme's background and surfaces pure black, which an AMOLED screen
 * shows by switching those pixels off. Every change of colour fades over a moment, so a new
 * song's [cover] washes over the app rather than snapping.
 */
@Composable
fun HihuTheme(
    dark: Boolean? = null,
    colors: ThemeColors = ThemeColors.Wallpaper,
    black: Boolean = false,
    /** Whether the window is short, so the views draw with [CompactMetrics]. */
    compact: Boolean = false,
    /**
     * The colour of the playing song's cover, when the theme is to follow it in place of
     * [colors]; null keeps [colors], as with no song or a song without a cover.
     */
    cover: Color? = null,
    content: @Composable () -> Unit,
) {
    val dark = dark ?: isSystemInDarkTheme()
    val context = LocalContext.current
    val seed = cover ?: colors.seed
    val wallpaper = seed == null && ThemeColors.wallpaperAvailable
    val base: ColorScheme = when {
        wallpaper && dark -> dynamicDarkColorScheme(context)
        wallpaper -> dynamicLightColorScheme(context)
        else -> remember(seed, dark) { seededScheme(seed ?: ThemeColors.Violet.seed!!, dark) }
    }
    val scheme = faded(
        when (dark && black) {
            true -> remember(base) { base.blackened() }
            false -> base
        },
    )
    ThemeSystemBars(dark)
    val metrics = when (compact) {
        true -> CompactMetrics
        false -> Metrics()
    }
    CompositionLocalProvider(LocalMetrics provides metrics, LocalDarkTheme provides dark) {
        MaterialTheme(colorScheme = scheme, content = content)
    }
}

/** Shortcuts to the theme values views need, mirroring [MaterialTheme]. */
object HihuTheme {
    val metrics: Metrics
        @Composable @ReadOnlyComposable get() = LocalMetrics.current
}

/**
 * Black background and the lowest surfaces, with the raised ones kept just above black so cards
 * and sheets still stand apart from the page.
 */
private fun ColorScheme.blackened(): ColorScheme = copy(
    background = Color.Black,
    surface = Color.Black,
    surfaceDim = Color.Black,
    surfaceContainerLowest = Color.Black,
    surfaceContainerLow = Color(0xFF080808),
    surfaceContainer = Color(0xFF101010),
    surfaceContainerHigh = Color(0xFF181818),
    surfaceContainerHighest = Color(0xFF222222),
    surfaceBright = Color(0xFF2A2A2A),
)

/** [target] with every colour moving to its new value over [THEME_FADE_MS] when it changes. */
@Composable
private fun faded(target: ColorScheme): ColorScheme = target.copy(
    primary = target.primary.faded(),
    onPrimary = target.onPrimary.faded(),
    primaryContainer = target.primaryContainer.faded(),
    onPrimaryContainer = target.onPrimaryContainer.faded(),
    inversePrimary = target.inversePrimary.faded(),
    secondary = target.secondary.faded(),
    onSecondary = target.onSecondary.faded(),
    secondaryContainer = target.secondaryContainer.faded(),
    onSecondaryContainer = target.onSecondaryContainer.faded(),
    tertiary = target.tertiary.faded(),
    onTertiary = target.onTertiary.faded(),
    tertiaryContainer = target.tertiaryContainer.faded(),
    onTertiaryContainer = target.onTertiaryContainer.faded(),
    background = target.background.faded(),
    onBackground = target.onBackground.faded(),
    surface = target.surface.faded(),
    onSurface = target.onSurface.faded(),
    surfaceVariant = target.surfaceVariant.faded(),
    onSurfaceVariant = target.onSurfaceVariant.faded(),
    surfaceTint = target.surfaceTint.faded(),
    inverseSurface = target.inverseSurface.faded(),
    inverseOnSurface = target.inverseOnSurface.faded(),
    outline = target.outline.faded(),
    outlineVariant = target.outlineVariant.faded(),
    surfaceBright = target.surfaceBright.faded(),
    surfaceDim = target.surfaceDim.faded(),
    surfaceContainerLowest = target.surfaceContainerLowest.faded(),
    surfaceContainerLow = target.surfaceContainerLow.faded(),
    surfaceContainer = target.surfaceContainer.faded(),
    surfaceContainerHigh = target.surfaceContainerHigh.faded(),
    surfaceContainerHighest = target.surfaceContainerHighest.faded(),
)

/** This colour, moving to a new value over [THEME_FADE_MS] rather than at once. */
@Composable
private fun Color.faded(): Color = animateColorAsState(this, tween(THEME_FADE_MS), label = "theme").value

/** How long the theme takes to move to new colours: long enough to read as a wash, not a blink. */
private const val THEME_FADE_MS = 1200

/** Below this luminance a background is dark. */
private const val HALF = 0.5f
