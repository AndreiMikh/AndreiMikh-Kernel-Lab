package com.sukisu.nova.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import com.materialkolor.dynamiccolor.ColorSpec
import com.sukisu.nova.data.repository.SettingsRepository
import com.sukisu.nova.data.repository.SettingsRepositoryImpl
import com.sukisu.nova.ui.LocalUiMode
import com.sukisu.nova.ui.UiMode
import com.sukisu.nova.ui.util.AppearanceOverlayStore
import com.sukisu.nova.ui.util.ResolvedAppearance
import top.yukonga.miuix.kmp.blur.LayerBackdrop

enum class ColorMode(val value: Int) {
    SYSTEM(0),
    LIGHT(1),
    DARK(2),
    MONET_SYSTEM(3),
    MONET_LIGHT(4),
    MONET_DARK(5),
    DARK_AMOLED(6);

    companion object {
        fun fromValue(value: Int) = entries.find { it.value == value } ?: SYSTEM
    }

    val isSystem: Boolean get() = value == 0 || value == 3
    val isDark: Boolean get() = value == 2 || value == 5 || value == 6
    val isAmoled: Boolean get() = value == 6
    val isMonet: Boolean get() = value >= 3

    fun toNonMonetMode(): Int = when (this) {
        MONET_SYSTEM -> 0
        MONET_LIGHT -> 1
        MONET_DARK, DARK_AMOLED -> 2
        else -> value
    }

    fun toMonetMode(): Int = when (this) {
        SYSTEM -> 3
        LIGHT -> 4
        DARK -> 5
        else -> value
    }
}

enum class PaletteStyle {
    TonalSpot,
    Neutral,
    Vibrant,
    Expressive,
    Rainbow,
    FruitSalad,
    Monochrome,
    Fidelity,
    Content,
    Cmf,
}

data class AppSettings(
    val colorMode: ColorMode,
    val keyColor: Int,
    val paletteStyle: PaletteStyle,
    val colorSpec: ColorSpec.SpecVersion,
    /** Static user/theme overrides applied on top of the generated palette. */
    val appearance: ResolvedAppearance? = null,
    /** Render Monet palettes on a pure black background in dark mode. */
    val miuixPureBlack: Boolean = false,
)

val PaletteStyle.supportsSpec2025: Boolean
    get() = this == PaletteStyle.TonalSpot ||
            this == PaletteStyle.Neutral ||
            this == PaletteStyle.Vibrant ||
            this == PaletteStyle.Expressive

fun ColorSpec.SpecVersion.effectiveFor(style: PaletteStyle): ColorSpec.SpecVersion =
    when {
        style == PaletteStyle.Cmf -> ColorSpec.SpecVersion.SPEC_2026
        this == ColorSpec.SpecVersion.SPEC_2026 -> ColorSpec.SpecVersion.SPEC_2021
        this == ColorSpec.SpecVersion.SPEC_2025 && !style.supportsSpec2025 -> ColorSpec.SpecVersion.SPEC_2021
        else -> this
    }

object ThemeController {
    fun getAppSettings(repo: SettingsRepository = SettingsRepositoryImpl()): AppSettings {
        val uiMode = repo.uiMode
        var colorModeValue = repo.themeMode

        if (uiMode == "miuix") {
            val miuixMonet = repo.miuixMonet
            val colorMode = ColorMode.fromValue(colorModeValue)
            colorModeValue = if (!miuixMonet && colorMode.isMonet) {
                colorMode.toNonMonetMode()
            } else if (miuixMonet && !colorMode.isMonet) {
                colorMode.toMonetMode()
            } else {
                colorModeValue
            }
        }

        val colorMode = ColorMode.fromValue(colorModeValue)
        val keyColor = repo.keyColor
        val paletteStyleStr = repo.colorStyle
        val paletteStyle = try {
            PaletteStyle.valueOf(paletteStyleStr)
        } catch (_: Exception) {
            PaletteStyle.TonalSpot
        }
        val colorSpecStr = repo.colorSpec
        val colorSpec = try {
            ColorSpec.SpecVersion.valueOf(colorSpecStr)
        } catch (_: Exception) {
            ColorSpec.SpecVersion.SPEC_2025
        }

        return AppSettings(
            colorMode = colorMode,
            keyColor = keyColor,
            paletteStyle = paletteStyle,
            colorSpec = colorSpec,
            appearance = AppearanceOverlayStore.load(repo),
            miuixPureBlack = repo.miuixPureBlack,
        )
    }
}

@Composable
fun KernelSUTheme(
    appSettings: AppSettings = ThemeController.getAppSettings(),
    uiMode: UiMode = LocalUiMode.current,
    content: @Composable () -> Unit
) {

    when (uiMode) {
        UiMode.Miuix -> MiuixKernelSUTheme(
            appSettings = appSettings,
            content = content
        )

        UiMode.Material -> MaterialKernelSUTheme(
            appSettings = appSettings,
            content = content
        )
    }
}

@Composable
@ReadOnlyComposable
fun isInDarkTheme(): Boolean {
    return when (LocalColorMode.current) {
        1, 4 -> false  // Force light mode
        2, 5, 6 -> true   // Force dark mode
        else -> isSystemInDarkTheme()  // Follow system (0 or default)
    }
}

val LocalColorMode = staticCompositionLocalOf { 0 }


val LocalAppSettings = staticCompositionLocalOf<AppSettings?> { null }

val LocalEnableBlur = staticCompositionLocalOf { false }

/** Progressive (edge gradient) blur behind the top and bottom bars. */
val LocalEnableProgressiveBlur = staticCompositionLocalOf { false }

/**
 * Collapse progress of the page's top bar (0 = expanded, 1 = collapsed).
 *
 * Large app bars publish their progress here while scrolling, and `TopBarVeil` reads it in the
 * draw phase so its blur band fades in as content scrolls under the bar and fades out again when
 * the list returns to the top. Bars that never publish (pinned or non-scrolling) keep the band
 * fully visible, matching the previous look.
 */
@Stable
class TopBarBandProgressState {
    var fraction by mutableFloatStateOf(1f)
}

val LocalTopBarBandProgress = staticCompositionLocalOf { TopBarBandProgressState() }

val LocalEnableFloatingBottomBar = staticCompositionLocalOf { false }

val LocalEnableFloatingBottomBarBlur = staticCompositionLocalOf { false }


val LocalEnableNavigationBadge = staticCompositionLocalOf { true }

val LocalModuleDescriptionMaxLines = staticCompositionLocalOf { 4 }

val LocalBackgroundImagePath = staticCompositionLocalOf { "" }

/** True while the shared window background is a dynamic wallpaper rather than a still image. */
val LocalDynamicWallpaperActive = staticCompositionLocalOf { false }

/**
 * Captures the app background image (and its scrim) exactly as drawn behind the navigation host.
 *
 * `layerBackdrop` only records the page it is attached to, so over a custom background the
 * unpainted parts of that layer are fully transparent. Miuix bar blurs sample that layer, and
 * transparent pixels bleed black into the result, so bars combine this backdrop underneath their
 * own page backdrop to blur what is actually on screen. Null when no capture is available.
 *
 * Everything drawn over the wallpaper (the scrim, appearance effects) has to stay inside the
 * captured layer: bars use these pixels as "what is behind me", so an overlay left outside the
 * capture makes the blurred bar brighter than the background it meets.
 */
val LocalAppBackgroundBackdrop = staticCompositionLocalOf<LayerBackdrop?> { null }

/**
 * A record-only backdrop holding the latest low-resolution frame of the dynamic wallpaper.
 *
 * A live WebView surface must never be captured into a Compose backdrop (vendor WebViews crash
 * before the first frame), so the renderer exports small canvas snapshots instead. Bars stack
 * this layer under their page layer exactly like [LocalAppBackgroundBackdrop]; null while no
 * frame is available yet, in which case bars fall back to their tint.
 */
val LocalDynamicWallpaperFrameBackdrop = staticCompositionLocalOf<LayerBackdrop?> { null }

/**
 * Latest low-resolution frame of the dynamic wallpaper, the raw bitmap behind
 * [LocalDynamicWallpaperFrameBackdrop].
 *
 * A backdrop can only be sampled inside the window that recorded it, so a surface living in its
 * own window (the MD3e full-screen search dialog) paints this snapshot directly instead of
 * sampling the page it can no longer see.
 */
val LocalDynamicWallpaperFrame = compositionLocalOf<State<ImageBitmap?>> { mutableStateOf(null) }

/**
 * Scrim the app paints over its background, or null when the background is not dimmed.
 *
 * Windows that reproduce the app background themselves (the MD3e search page) apply the same scrim
 * so they match the page behind them.
 */
val LocalBackgroundScrim = staticCompositionLocalOf<Color?> { null }

val LocalCardBackgroundAlpha = staticCompositionLocalOf { 0.6f }

@Composable
fun backgroundAwareCardColors(
    color: androidx.compose.ui.graphics.Color = top.yukonga.miuix.kmp.theme.MiuixTheme.colorScheme.surfaceContainer,
    contentColor: androidx.compose.ui.graphics.Color = top.yukonga.miuix.kmp.theme.MiuixTheme.colorScheme.onSurfaceContainer,
    backgroundAlpha: Float = LocalCardBackgroundAlpha.current,
): top.yukonga.miuix.kmp.basic.CardColors {
    val adjusted = if (LocalBackgroundImagePath.current.isNotEmpty()) {
        color.copy(alpha = backgroundAlpha)
    } else {
        color
    }
    return top.yukonga.miuix.kmp.basic.CardDefaults.defaultColors(
        color = adjusted,
        contentColor = contentColor,
    )
}

@Composable
fun backgroundAwareColor(
    color: androidx.compose.ui.graphics.Color,
    backgroundAlpha: Float = LocalCardBackgroundAlpha.current,
): androidx.compose.ui.graphics.Color {
    return if (LocalBackgroundImagePath.current.isNotEmpty()) {
        color.copy(alpha = backgroundAlpha)
    } else {
        color
    }
}

