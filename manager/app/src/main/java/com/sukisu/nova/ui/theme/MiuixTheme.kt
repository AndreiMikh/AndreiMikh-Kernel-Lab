package com.sukisu.nova.ui.theme

import android.app.Activity
import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.core.view.WindowInsetsControllerCompat
import com.materialkolor.dynamiccolor.ColorSpec
import com.sukisu.nova.ui.webui.MonetColorsProvider
import top.yukonga.miuix.kmp.theme.ColorSchemeMode
import top.yukonga.miuix.kmp.theme.Colors
import top.yukonga.miuix.kmp.theme.LocalContentColor
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.theme.ThemeColorSpec
import top.yukonga.miuix.kmp.theme.ThemeController
import top.yukonga.miuix.kmp.theme.ThemePaletteStyle

@Composable
fun MiuixKernelSUTheme(
    appSettings: AppSettings,
    content: @Composable () -> Unit
) {
    val context = LocalContext.current
    val systemDarkTheme = isSystemInDarkTheme()
    val darkTheme = appSettings.colorMode.isDark || (appSettings.colorMode.isSystem && systemDarkTheme)
    val controller = rememberMiuixThemeController(appSettings, darkTheme)

    MiuixTheme(
        controller = controller,
        content = {
            LaunchedEffect(darkTheme) {
                val window = (context as? Activity)?.window ?: return@LaunchedEffect
                WindowInsetsControllerCompat(window, window.decorView).apply {
                    isAppearanceLightStatusBars = !darkTheme
                    isAppearanceLightNavigationBars = !darkTheme
                }
            }
            val baseColors = MiuixTheme.colorScheme
            val hasCustomBackground = LocalBackgroundImagePath.current.isNotEmpty()
            // Miuix mutes disabled text to ~38% alpha. Over a translucent card on top of a
            // custom background that is barely legible, so keep the disabled look but raise
            // the contrast.
            //
            // Always hand a fresh Colors instance to the nested theme. MiuixTheme() copies into
            // a remembered Colors object and a remembered snapshot here would keep the palette
            // from before a light/dark, key color or monet change (until the app is restarted).
            val readableColors = if (hasCustomBackground) {
                baseColors.copy(
                    disabledOnSurface = baseColors.onSurface.copy(alpha = 0.85f),
                    disabledOnSecondary = baseColors.onSecondary.copy(alpha = 0.85f),
                    disabledOnSecondaryVariant = baseColors.onSurface.copy(alpha = 0.85f),
                )
            } else {
                baseColors.copy()
            }
            // Overlay after the background-aware contrast tweak: an explicit theme/user colour
            // always wins. The tokens are resolved once per theme change, not per frame.
            val overlaidColors = readableColors.withAppearance(appSettings.appearance?.colorsFor(darkTheme))
            val pureBlack = appSettings.miuixPureBlack && appSettings.colorMode.isMonet && darkTheme
            val themeColors = if (pureBlack) overlaidColors.withPureBlackBackground() else overlaidColors
            MiuixTheme(themeColors) {
                MonetColorsProvider.UpdateCss()
                CompositionLocalProvider(
                    LocalContentColor provides MiuixTheme.colorScheme.onBackground,
                ) {
                    content()
                }
            }
        }
    )
}

@Composable
internal fun rememberMiuixThemeController(appSettings: AppSettings, darkTheme: Boolean): ThemeController {
    val context = LocalContext.current
    val seed = when {
        appSettings.keyColor != 0 -> Color(appSettings.keyColor)
        // System dynamic colours need Android 12; older devices keep a fixed seed.
        appSettings.colorMode.isMonet && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S ->
            (if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)).primary
        appSettings.colorMode.isMonet -> FallbackSeedColor
        else -> null
    }
    return remember(appSettings, darkTheme, seed) {
        ThemeController(
            colorSchemeMode = when (appSettings.colorMode) {
                ColorMode.SYSTEM -> ColorSchemeMode.System
                ColorMode.LIGHT -> ColorSchemeMode.Light
                ColorMode.DARK -> ColorSchemeMode.Dark
                ColorMode.MONET_SYSTEM -> ColorSchemeMode.MonetSystem
                ColorMode.MONET_LIGHT -> ColorSchemeMode.MonetLight
                ColorMode.MONET_DARK, ColorMode.DARK_AMOLED -> ColorSchemeMode.MonetDark
            },
            keyColor = seed,
            isDark = darkTheme,
            paletteStyle = try {
                ThemePaletteStyle.valueOf(appSettings.paletteStyle.name)
            } catch (_: Exception) {
                ThemePaletteStyle.TonalSpot
            },
            colorSpec = when (appSettings.colorSpec.effectiveFor(appSettings.paletteStyle)) {
                ColorSpec.SpecVersion.SPEC_2021 -> ThemeColorSpec.Spec2021
                else -> ThemeColorSpec.Spec2025
            },
        )
    }
}

internal fun Colors.withPureBlackBackground(): Colors = copy(background = Color.Black, surface = Color.Black)
