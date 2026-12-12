package com.sukisu.nova.ui.util

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import com.sukisu.nova.ui.component.liquid.rememberCombinedBackdrop
import com.sukisu.nova.ui.theme.LocalAppBackgroundBackdrop
import com.sukisu.nova.ui.theme.LocalBackgroundImagePath
import com.sukisu.nova.ui.theme.LocalCardBackgroundAlpha
import com.sukisu.nova.ui.theme.LocalDynamicWallpaperFrameBackdrop
import com.sukisu.nova.ui.theme.LocalEnableProgressiveBlur
import com.sukisu.nova.ui.theme.LocalTopBarBandProgress
import top.yukonga.miuix.kmp.basic.ScrollBehavior
import top.yukonga.miuix.kmp.blur.Backdrop
import top.yukonga.miuix.kmp.blur.BlendColorEntry
import top.yukonga.miuix.kmp.blur.BlurColors
import top.yukonga.miuix.kmp.blur.LayerBackdrop
import top.yukonga.miuix.kmp.blur.ProgressiveBlur
import top.yukonga.miuix.kmp.blur.progressiveTextureBlur
import top.yukonga.miuix.kmp.blur.rememberLayerBackdrop
import top.yukonga.miuix.kmp.blur.textureBlur
import top.yukonga.miuix.kmp.material.isRuntimeShaderSupported
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * Backdrop of the page currently on screen, published by the navigation host.
 *
 * Miuix dialogs, menus and search surfaces sample it so their frost matches the page behind them.
 */
val LocalPageBackdrop = compositionLocalOf<LayerBackdrop?> { null }

/**
 * Capture the current page handed to its top bar through `BlurredBar`.
 *
 * The top bar is a glass app bar and frosts itself, so `BlurredBar` only forwards the capture here
 * instead of painting a band of its own. The bar stacks the wallpaper sources under it before
 * sampling, which is what keeps the glass correct over a custom background or a dynamic wallpaper.
 */
val LocalMiuixTopBarBackdrop = compositionLocalOf<LayerBackdrop?> { null }

/** Blur radius shared by the standard bar blur and its progressive variant. */
const val BarBlurRadius: Float = 25f

/**
 * Solid-enough tint layered over the bar blur. Over a custom background the cards already use
 * [LocalCardBackgroundAlpha], so the bar follows them; without one the tint has to be strong
 * enough to keep the bar chrome readable while content scrolls underneath.
 */
const val OpaqueBarTintAlpha = 0.87f

@Composable
fun rememberBlurBackdrop(
    enableBlur: Boolean,
    allowProgressive: Boolean = true,
): LayerBackdrop? {
    // The progressive mode draws a blur band even when the plain bar blur is off, so it needs the
    // same page capture. It follows its own switch only; the glass top-bar style is chrome and
    // does not force a capture (the glass frost follows the blur switches like every other bar).
    // Callers that only want the page layer for another purpose can opt out.
    val progressiveBlur = allowProgressive &&
        LocalEnableProgressiveBlur.current &&
        isRuntimeShaderSupported()
    if (!enableBlur && !progressiveBlur) return null
    if (!isRuntimeShaderSupported()) return null
    val hasCustomBackground = LocalBackgroundImagePath.current.isNotEmpty()
    val surfaceColor = MiuixTheme.colorScheme.surface
    // Without a custom background the layer has to be opaque on its own. With one, the page
    // stays transparent so the wallpaper shows through, and BlurredBar adds the wallpaper back
    // underneath when it samples this layer.
    return rememberLayerBackdrop(
        backgroundColor = if (hasCustomBackground) Color.Unspecified else surfaceColor,
    )
}

/**
 * Stacks the app background under the page layer captured by [backdrop].
 *
 * Over a custom background the page layer is transparent wherever the page paints nothing, and
 * blurring those pixels bleeds black into the bar. The background image fills exactly those
 * pixels, so drawing both layers reproduces what is really on screen behind the bar.
 *
 * Returns null when only the page layer is available; [BlurredBar] then falls back to a plain
 * translucent surface instead of blurring an incomplete backdrop.
 */
@Composable
fun rememberBackdropWithAppBackground(backdrop: Backdrop?): Backdrop? {
    // A dynamic wallpaper can never be captured live; its renderer exports frame snapshots as a
    // record-only layer instead. Use that in place of the still-image capture whenever present.
    // The page layer stays mandatory: without it the caller has already decided there is no
    // usable blur (unsupported effect or blur switched off).
    val dynamicFrame = LocalDynamicWallpaperFrameBackdrop.current
    if (dynamicFrame != null && backdrop != null) {
        return rememberCombinedBackdrop(dynamicFrame, backdrop)
    }
    if (backdrop == null) return null
    val appBackground = LocalAppBackgroundBackdrop.current
    if (appBackground != null) return rememberCombinedBackdrop(appBackground, backdrop)
    // Over a custom background the page layer alone is transparent wherever nothing is drawn,
    // so leaving it out is only safe when the layer was filled with the opaque surface color.
    return backdrop.takeIf { LocalBackgroundImagePath.current.isEmpty() }
}

/**
 * Modifier that paints the progressive edge blur behind a bar.
 *
 * The blur ramps from [gradient]'s strong edge (usually the screen edge) to a fully sharp,
 * full-resolution clear end, so content fades out of blur instead of meeting the bar with a hard
 * line. Works over a custom background (the wallpaper is layered under the page capture) and
 * without one (the page layer is opaque, so only scrolling content changes).
 *
 * [shape] clips the effect, so a floating pill only blurs inside its own outline and leaves the
 * page elements around it untouched.
 */
// Remembered conditional modifier: it cannot be a plain Modifier extension because the shader
// support, backdrop, and remember-key composition all have to happen in the caller's scope.
@Suppress("ModifierFactoryExtensionFunction")
@Composable
fun rememberProgressiveBarBlurModifier(
    backdrop: Backdrop?,
    gradient: ProgressiveBlur,
    tint: Color,
    tintAlpha: Float,
    blurRadius: Float = BarBlurRadius,
    shape: Shape = RectangleShape,
): Modifier {
    if (!isRuntimeShaderSupported()) return Modifier
    val effectiveBackdrop = rememberBackdropWithAppBackground(backdrop) ?: return Modifier
    return remember(effectiveBackdrop, gradient, tint, tintAlpha, blurRadius, shape) {
        Modifier.progressiveTextureBlur(
            backdrop = effectiveBackdrop,
            shape = shape,
            blurRadius = blurRadius,
            gradient = gradient,
            colors = BlurColors(
                blendColors = listOf(BlendColorEntry(color = tint.copy(alpha = tintAlpha))),
            ),
        )
    }
}

@Composable
fun BlurredBar(
    backdrop: LayerBackdrop?,
    modifier: Modifier = Modifier,
    scrollBehavior: ScrollBehavior? = null,
    blurActive: Boolean? = null,
    progressiveGradient: ProgressiveBlur = ProgressiveBlur.Top,
    content: @Composable () -> Unit,
) {
    if (progressiveGradient == ProgressiveBlur.Top) {
        // The top bar is the glass app bar now: it paints its own band and samples the backdrop
        // directly, so painting one here too would frost the bar twice. Only hand it the capture.
        CompositionLocalProvider(LocalMiuixTopBarBackdrop provides backdrop) {
            content()
        }
        return
    }
    val isScrolled by remember(scrollBehavior) {
        derivedStateOf {
            scrollBehavior?.state?.collapsedFraction?.let { it > 0.01f } ?: true
        }
    }
    // The band frosts while the page scrolls under the bar (or always, on pages without a
    // collapsing bar), and the switches decide whether a frost is possible at all.
    val effectiveBlurActive = blurActive ?: (scrollBehavior == null || isScrolled)
    val progressiveBlur = LocalEnableProgressiveBlur.current && isRuntimeShaderSupported()
    val hasCustomBackground = LocalBackgroundImagePath.current.isNotEmpty()
    val cardAlpha = LocalCardBackgroundAlpha.current
    val surfaceColor = MiuixTheme.colorScheme.surface
    val blurBackdrop = rememberBackdropWithAppBackground(backdrop)
    // Over a custom background the cards already use the shared card alpha, so the bar follows
    // them; without one the tint has to be strong enough to keep the chrome readable while
    // content scrolls underneath.
    val tintAlpha = if (hasCustomBackground) cardAlpha else OpaqueBarTintAlpha

    val blurModifier = when {
        progressiveBlur && blurBackdrop != null -> {
            // The gradient itself is always installed; the band's alpha follows the collapse so
            // it is invisible at rest and fades in as content scrolls underneath.
            rememberProgressiveBarBlurModifier(
                backdrop = backdrop,
                gradient = progressiveGradient,
                tint = surfaceColor,
                tintAlpha = tintAlpha,
                blurRadius = BarBlurRadius,
            )
        }
        progressiveBlur -> {
            // No sampleable wallpaper/page layer (for example a dynamic wallpaper whose frame
            // could not be captured). Keep the bar readable instead of leaving it transparent.
            Modifier.background(surfaceColor.copy(alpha = tintAlpha))
        }
        blurBackdrop != null && effectiveBlurActive -> Modifier.textureBlur(
            backdrop = blurBackdrop,
            shape = RectangleShape,
            blurRadius = BarBlurRadius,
            colors = BlurColors(
                blendColors = listOf(
                    BlendColorEntry(color = surfaceColor.copy(tintAlpha)),
                ),
            ),
        )
        // No band is drawn (blur switched off, or a wallpaper the shader cannot sample). Over a
        // wallpaper the bar still needs a soft scrim, otherwise a transparent bar leaves the
        // title and its controls sitting on a busy image.
        hasCustomBackground -> Modifier.background(
            Brush.verticalGradient(
                0f to surfaceColor.copy(alpha = 0.30f),
                0.65f to surfaceColor.copy(alpha = 0.12f),
                1f to surfaceColor.copy(alpha = 0f),
            )
        )
        else -> Modifier
    }

    // Fade the frost with the collapse so the band appears while content scrolls under the bar
    // and fades out again when the list returns to the top. The no-blur scrim branches stay
    // constant so the floating chrome remains readable at rest.
    val bandVisible = progressiveBlur || (blurBackdrop != null && effectiveBlurActive)
    // Pages that do not pass their scroll behavior here still publish the bar's collapse through
    // LocalTopBarBandProgress, so the band fades everywhere a large bar is collapsing.
    val bandProgress = LocalTopBarBandProgress.current
    val bandAlpha: () -> Float = remember(scrollBehavior, bandProgress) {
        {
            val state = scrollBehavior?.state
            when {
                state == null -> bandProgress.fraction.coerceIn(0f, 1f)
                state.heightOffsetLimit == 0f -> 1f
                else -> (state.collapsedFraction * 3f).coerceIn(0f, 1f)
            }
        }
    }
    Box(modifier = modifier) {
        // Separate full-size layer: the fade must only affect the band, never the bar content on
        // top of it.
        Box(
            modifier = Modifier
                .matchParentSize()
                // The layer must wrap the blur modifier (outermost) for the alpha to apply.
                .graphicsLayer { alpha = if (bandVisible) bandAlpha() else 1f }
                .then(blurModifier),
        )
        content()
    }
}
