package com.sukisu.nova.ui.component.material

import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Shader
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.LayerDrawable
import android.view.Gravity
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.ExpandedFullScreenContainedSearchBar
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SearchBar
import androidx.compose.material3.SearchBarDefaults
import androidx.compose.material3.SearchBarValue
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.TopAppBarScrollBehavior
import androidx.compose.material3.rememberContainedSearchBarState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogWindowProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.nav.gesture.WindowNavigationEventBridge
import com.sukisu.nova.ui.theme.LocalBackgroundImagePath
import com.sukisu.nova.ui.theme.LocalBackgroundScrim
import com.sukisu.nova.ui.theme.LocalDynamicWallpaperActive
import com.sukisu.nova.ui.theme.LocalDynamicWallpaperFrame
import com.sukisu.nova.ui.theme.backgroundAwareColor

@Composable
fun SearchAppBar(
    title: @Composable () -> Unit,
    searchText: String,
    onSearchTextChange: (String) -> Unit,
    onClearClick: () -> Unit,
    snackbarHostState: SnackbarHostState,
    navigationIcon: @Composable (() -> Unit)? = null,
    actions: @Composable (() -> Unit)? = null,
    scrollBehavior: TopAppBarScrollBehavior? = null,
    defaultContent: @Composable BoxScope.(bottomPadding: Dp, closeSearch: () -> Unit) -> Unit = { _, _ -> },
    searchContent: @Composable BoxScope.(bottomPadding: Dp, closeSearch: () -> Unit) -> Unit = { _, _ -> }
) {
    val keyboardController = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current
    val scaledDensity = LocalDensity.current
    val interactionSource = remember { MutableInteractionSource() }

    val scope = rememberCoroutineScope()
    val searchBarState = rememberContainedSearchBarState()
    val textFieldState = rememberTextFieldState()
    val currentQuery = textFieldState.text.toString()
    val latestSearchText by rememberUpdatedState(searchText)
    val isSearchExpanded = searchBarState.currentValue != SearchBarValue.Collapsed || searchBarState.targetValue != SearchBarValue.Collapsed
    var previousSearchBarValue by remember { mutableStateOf(searchBarState.currentValue) }
    var shouldClearOnCollapse by remember { mutableStateOf(true) }
    val clearSearchText: () -> Unit = {
        textFieldState.setTextAndPlaceCursorAtEnd("")
        onClearClick()
    }
    val collapseAndClear: () -> Unit = {
        shouldClearOnCollapse = false
        clearSearchText()
        scope.launch { searchBarState.animateToCollapsed() }
        focusManager.clearFocus()
        keyboardController?.hide()
    }

    DisposableEffect(Unit) {
        onDispose {
            keyboardController?.hide()
        }
    }

    LaunchedEffect(searchText) {
        val current = textFieldState.text.toString()
        if (current != searchText) {
            textFieldState.setTextAndPlaceCursorAtEnd(searchText)
        }
    }

    LaunchedEffect(textFieldState, latestSearchText) {
        snapshotFlow { textFieldState.text.toString() }
            .distinctUntilChanged()
            .collect { value ->
                if (value != latestSearchText) {
                    onSearchTextChange(value)
                }
            }
    }

    LaunchedEffect(searchBarState) {
        snapshotFlow { searchBarState.currentValue }
            .distinctUntilChanged()
            .collect { value ->
                val collapsedFromExpanded =
                    previousSearchBarValue != SearchBarValue.Collapsed && value == SearchBarValue.Collapsed
                previousSearchBarValue = value
                if (collapsedFromExpanded) {
                    if (shouldClearOnCollapse) {
                        clearSearchText()
                    }
                    shouldClearOnCollapse = true
                    focusManager.clearFocus()
                    keyboardController?.hide()
                }
            }
    }

    BackHandler(isSearchExpanded) {
        if (isSearchExpanded) {
            collapseAndClear()
        }
    }

    val inputField: @Composable () -> Unit = {
        CompositionLocalProvider(LocalDensity provides scaledDensity) {
            SearchBarDefaults.InputField(
                textFieldState = textFieldState,
                searchBarState = searchBarState,
                onSearch = {
                    focusManager.clearFocus()
                    keyboardController?.hide()
                },
                leadingIcon = {
                    if (isSearchExpanded) {
                        IconButton(
                            modifier = Modifier.padding(end = 8.dp),
                            onClick = { collapseAndClear() },
                            colors = IconButtonDefaults.iconButtonColors(
                                containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                                contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                            ),
                        ) {
                            Icon(Icons.AutoMirrored.Rounded.ArrowBack, null)
                        }
                    } else {
                        Icon(Icons.Filled.Search, null)
                    }
                },
                trailingIcon = {
                    if (isSearchExpanded && currentQuery.isNotEmpty()) {
                        IconButton(
                            onClick = { clearSearchText() },
                            content = { Icon(Icons.Filled.Close, null) }
                        )
                    }
                },
                interactionSource = interactionSource
            )
        }
    }

    val hasCustomBackground = LocalBackgroundImagePath.current.isNotEmpty()
    Surface(
        color = if (hasCustomBackground) {
            // The wallpaper is the page background, so the bar keeps no surface of its own and
            // only the search pill is painted.
            Color.Transparent
        } else {
            MaterialTheme.colorScheme.surfaceContainer
        }
    ) {
        Column(
            modifier = Modifier.fillMaxWidth()
        ) {
            LargeFlexibleTopAppBar(
                title = title,
                colors = expressiveTopAppBarColors(
                    containerColor = if (hasCustomBackground) Color.Transparent else MaterialTheme.colorScheme.surfaceContainer,
                    scrolledContainerColor = if (hasCustomBackground) Color.Transparent else MaterialTheme.colorScheme.surfaceContainer,
                ),
                navigationIcon = { if (navigationIcon != null) navigationIcon() },
                actions = { if (actions != null) actions() },
                windowInsets = WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal),
                scrollBehavior = scrollBehavior
            )

            SearchBar(
                modifier = Modifier
                    .fillMaxWidth()
                    .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
                    .padding(horizontal = 16.dp)
                    // MD3E's InputField enforces InputFieldHeight (56dp) internally. A shorter
                    // fixed height clips the query text vertically, so keep the default here.
                    .padding(bottom = 13.dp),

                state = searchBarState,
                inputField = inputField,
                colors = SearchBarDefaults.colors(
                    // Follow the wallpaper when one is active, exactly like the cards behind it.
                    containerColor = backgroundAwareColor(
                        MaterialTheme.colorScheme.surfaceContainerHighest
                    ),
                ),
            )
        }
    }

    ExpandedFullScreenContainedSearchBar(
        state = searchBarState,
        inputField = inputField,
        colors = SearchBarDefaults.colors(containerColor = Color.Transparent),
        windowInsets = { SearchBarDefaults.fullScreenWindowInsets.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal) },
        content = {
            // The dialog window paints the app background itself, so the expanded bar is a page of
            // its own instead of a see-through sheet over the list behind it. Fade the whole window
            // so the page arrives over the list instead of replacing it in a single frame.
            SearchPageBackground(
                base = MaterialTheme.colorScheme.surfaceContainerLow,
                visible = searchBarState.targetValue == SearchBarValue.Expanded,
            )
            WindowNavigationEventBridge()
            val bottomPadding = SearchBarDefaults.fullScreenWindowInsets.asPaddingValues().calculateBottomPadding()
            Box(modifier = Modifier.fillMaxSize()) {
                if (currentQuery.isNotEmpty()) {
                    searchContent(bottomPadding, collapseAndClear)
                } else {
                    defaultContent(bottomPadding, collapseAndClear)
                }
                Box(
                    Modifier
                        .align(Alignment.BottomCenter)
                        .navigationBarsPadding()
                        .imePadding()
                        .padding(bottom = 16.dp)
                ) {
                    SnackBarHost(hostState = snackbarHostState)
                }
            }
        }
    )
}

/**
 * Gives the expanded search its own page instead of a window onto the page behind it.
 *
 * `ExpandedFullScreenContainedSearchBar` renders in a dialog window that is transparent, so
 * whatever the bar leaves unpainted is the activity behind it: cards, rows, the bottom bar. Unlike
 * a composable in the page, that window cannot sample the activity's backdrop layers, so this puts
 * the app background into the dialog window itself: the custom image (centre-cropped the way the
 * app draws it) or the latest dynamic-wallpaper frame, with the app scrim on top, and the plain
 * container colour when no wallpaper is set.
 */
@Composable
private fun SearchPageBackground(base: Color, visible: Boolean) {
    val view = LocalView.current
    val window = remember(view) { (view.parent as? DialogWindowProvider)?.window }
    val path = LocalBackgroundImagePath.current
    val dynamicWallpaper = LocalDynamicWallpaperActive.current
    val frame by LocalDynamicWallpaperFrame.current
    val scrim = LocalBackgroundScrim.current
    val metrics = view.resources.displayMetrics
    // Decoding and cropping the wallpaper is too much work for a composition.
    val still by produceState<Bitmap?>(null, path, dynamicWallpaper, metrics.widthPixels, metrics.heightPixels) {
        value = if (!dynamicWallpaper && path.isNotEmpty()) {
            withContext(Dispatchers.IO) {
                decodeWallpaper(path, metrics.widthPixels, metrics.heightPixels)
            }
        } else {
            null
        }
    }
    val wallpaper = if (dynamicWallpaper) frame?.asAndroidBitmap() else still
    // The wallpaper path keeps the image itself; a dynamic wallpaper only exists as a 128px frame
    // snapshot, which would smear if stretched, so it sits under a strong coat of the container
    // colour and only tints the page.
    val veilAlpha = if (dynamicWallpaper) 0.9f else 0f
    val drawable = remember(wallpaper, scrim, base, veilAlpha) {
        pageBackgroundDrawable(view.resources, wallpaper, scrim, base, veilAlpha)
    }
    LaunchedEffect(window, drawable) {
        window ?: return@LaunchedEffect
        // The wallpaper already carries the app scrim, so the dialog must not dim it again.
        window.setDimAmount(0f)
        window.setBackgroundDrawable(drawable)
    }
    // Fading the decor fades the window background with it, which is what makes the page arrive as
    // one piece. Animating the Compose content alone would leave the wallpaper popping in.
    val pageAlpha = remember { Animatable(0f) }
    LaunchedEffect(visible, window) {
        window ?: return@LaunchedEffect
        pageAlpha.animateTo(
            targetValue = if (visible) 1f else 0f,
            animationSpec = tween(durationMillis = 400, easing = LinearEasing),
        ) {
            window.decorView.alpha = value
        }
    }
}

/** Centre-crops [path] to the window like `ContentScale.Crop` does for the page background. */
private fun decodeWallpaper(path: String, width: Int, height: Int): Bitmap? = try {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(path, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0 || width <= 0 || height <= 0) {
        null
    } else {
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= width && bounds.outHeight / (sample * 2) >= height) {
            sample *= 2
        }
        val source = BitmapFactory.decodeFile(
            path,
            BitmapFactory.Options().apply { inSampleSize = sample },
        )
        if (source == null) {
            null
        } else {
            val scale = maxOf(width / source.width.toFloat(), height / source.height.toFloat())
            val cropWidth = (width / scale).toInt().coerceIn(1, source.width)
            val cropHeight = (height / scale).toInt().coerceIn(1, source.height)
            val cropped = Bitmap.createBitmap(
                source,
                (source.width - cropWidth) / 2,
                (source.height - cropHeight) / 2,
                cropWidth,
                cropHeight,
            )
            val scaled = Bitmap.createScaledBitmap(cropped, width, height, true)
            if (cropped !== scaled) cropped.recycle()
            if (source !== cropped) source.recycle()
            scaled
        }
    }
} catch (_: Throwable) {
    null
}

private fun pageBackgroundDrawable(
    resources: Resources,
    wallpaper: Bitmap?,
    scrim: Color?,
    base: Color,
    veilAlpha: Float,
): Drawable {
    if (wallpaper == null || wallpaper.isRecycled) return ColorDrawable(base.toArgb())
    val image = BitmapDrawable(resources, wallpaper).apply {
        gravity = Gravity.FILL
        isFilterBitmap = true
    }
    val layers = buildList {
        add(image)
        if (veilAlpha > 0f) add(ColorDrawable(base.copy(alpha = veilAlpha).toArgb()))
        scrim?.let { add(ColorDrawable(it.toArgb())) }
        // MD3e draws no field container in the expanded bar, so the title row sits straight on the
        // wallpaper. Fade the plain container colour over the header, like TopBarVeil does for the
        // page bars, and let the wallpaper take over below it.
        add(TopScrimDrawable(base, resources.displayMetrics.density * 220f))
    }
    return LayerDrawable(layers.toTypedArray())
}

/** Solid [color] at the top edge fading to nothing, so both window backgrounds stay readable. */
private class TopScrimDrawable(
    private val color: Color,
    private val heightPx: Float,
) : Drawable() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    override fun draw(canvas: Canvas) {
        val height = kotlin.math.min(bounds.height().toFloat(), heightPx)
        if (height <= 0f) return
        paint.shader = LinearGradient(
            0f,
            bounds.top.toFloat(),
            0f,
            bounds.top + height,
            color.copy(alpha = 0.92f).toArgb(),
            color.copy(alpha = 0f).toArgb(),
            Shader.TileMode.CLAMP,
        )
        canvas.drawRect(
            bounds.left.toFloat(),
            bounds.top.toFloat(),
            bounds.right.toFloat(),
            bounds.top + height,
            paint,
        )
    }

    override fun setAlpha(alpha: Int) {
        paint.alpha = alpha
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        paint.colorFilter = colorFilter
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}
