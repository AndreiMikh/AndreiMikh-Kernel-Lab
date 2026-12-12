package com.sukisu.nova.ui.component.miuix

import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.sukisu.nova.ui.component.bottombar.LocalRailCenterObstructionStart
import com.sukisu.nova.ui.component.bottombar.LocalRailTitleAlpha
import com.sukisu.nova.ui.component.bottombar.miuixSafeInsets
import com.sukisu.nova.ui.util.LocalMiuixTopBarBackdrop
import com.sukisu.nova.ui.util.rememberBackdropWithAppBackground
import com.sukisu.nova.ui.util.shouldShowSplitPane
import top.yukonga.miuix.kmp.basic.ScrollBehavior
import top.yukonga.miuix.kmp.basic.TopAppBarDefaults
import top.yukonga.miuix.kmp.glass.GlassTopAppBar
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * The page's large title bar, backed by the library's glass app bar.
 *
 * Everything Miuix draws here now comes from [GlassTopAppBar]: the collapsible large title, the
 * glass action buttons, the progressive band under the bar and the scroll driven fade. SukiSU only
 * adds what the library cannot know about:
 *
 * - the capture composed by the page's `BlurredBar` is stacked with the wallpaper sources, so the
 *   glass samples the real backdrop for a static custom background and for the frame snapshots of
 *   a dynamic wallpaper instead of blurring a half transparent page layer;
 * - the collapsed navigation rail publishes where its pill ends, so a centred title narrows rather
 *   than sliding underneath it.
 *
 * The `color`/`titleColor`/padding parameters are kept for the existing call sites; the glass style
 * owns its own chrome, so they are no longer read.
 */
@Composable
fun TopAppBar(
    title: String,
    modifier: Modifier = Modifier,
    color: Color = MiuixTheme.colorScheme.surface,
    titleColor: Color = MiuixTheme.colorScheme.onSurface,
    largeTitle: String = title,
    largeTitleColor: Color = MiuixTheme.colorScheme.onSurface,
    subtitle: String = "",
    subtitleColor: Color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
    navigationIcon: @Composable () -> Unit = {},
    actions: @Composable RowScope.() -> Unit = {},
    scrollBehavior: ScrollBehavior? = null,
    defaultWindowInsetsPadding: Boolean = true,
    contentModifier: Modifier = Modifier,
    titlePadding: Dp = TopAppBarDefaults.TitlePadding,
    navigationIconPadding: Dp = TopAppBarDefaults.NavigationIconPadding,
    actionIconPadding: Dp = TopAppBarDefaults.ActionIconPadding,
    bottomContent: @Composable () -> Unit = {},
) {
    GlassTopBar(
        title = title,
        modifier = modifier,
        contentModifier = contentModifier,
        // A split pane keeps a pinned bar: there is no room for a collapsing large title.
        expandable = !shouldShowSplitPane(),
        largeTitle = largeTitle,
        subtitle = subtitle,
        navigationIcon = navigationIcon,
        actions = actions,
        scrollBehavior = scrollBehavior,
        defaultWindowInsetsPadding = defaultWindowInsetsPadding,
        bottomContent = bottomContent,
    )
}

/**
 * The page's pinned small bar, backed by the same glass app bar. [expandable] stays off so the bar
 * keeps its compact height on every window size.
 */
@Composable
fun SmallTopAppBar(
    title: String,
    modifier: Modifier = Modifier,
    color: Color = MiuixTheme.colorScheme.surface,
    titleColor: Color = MiuixTheme.colorScheme.onSurface,
    subtitle: String = "",
    subtitleColor: Color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
    navigationIcon: @Composable () -> Unit = {},
    actions: @Composable RowScope.() -> Unit = {},
    scrollBehavior: ScrollBehavior? = null,
    defaultWindowInsetsPadding: Boolean = true,
    contentModifier: Modifier = Modifier,
    titlePadding: Dp = TopAppBarDefaults.TitlePadding,
    navigationIconPadding: Dp = TopAppBarDefaults.NavigationIconPadding,
    actionIconPadding: Dp = TopAppBarDefaults.ActionIconPadding,
    bottomContent: @Composable () -> Unit = {},
) {
    GlassTopBar(
        title = title,
        modifier = modifier,
        contentModifier = contentModifier,
        expandable = false,
        largeTitle = title,
        subtitle = subtitle,
        navigationIcon = navigationIcon,
        actions = actions,
        scrollBehavior = scrollBehavior,
        defaultWindowInsetsPadding = defaultWindowInsetsPadding,
        bottomContent = bottomContent,
    )
}

@Composable
private fun GlassTopBar(
    title: String,
    modifier: Modifier,
    contentModifier: Modifier,
    expandable: Boolean,
    largeTitle: String,
    subtitle: String,
    navigationIcon: @Composable () -> Unit,
    actions: @Composable RowScope.() -> Unit,
    scrollBehavior: ScrollBehavior?,
    defaultWindowInsetsPadding: Boolean,
    bottomContent: @Composable () -> Unit,
) {
    // The page handed its capture to BlurredBar; stacking the wallpaper sources under it is what
    // makes the glass work over a custom background (still image) and over a dynamic wallpaper
    // (exported frame snapshots) instead of sampling an empty layer.
    val pageBackdrop = LocalMiuixTopBarBackdrop.current
    val glassBackdrop = rememberBackdropWithAppBackground(pageBackdrop)
    // The bar spans the whole window, status bar included: its content carries the insets, which
    // is what lets the glass sit under the status bar like the upstream bars do. Anything the page
    // passes in — the search transition, for instance — wraps the padded content, so it animates
    // the whole header the same way the upstream bars do.
    val contentInsets = miuixSafeInsets().only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)
    GlassTopAppBar(
        title = title,
        modifier = modifier,
        contentModifier = contentModifier.then(Modifier.windowInsetsPadding(contentInsets)),
        expandable = expandable,
        // The band belongs to the upstream bar: it fades in with the scroll instead of following
        // the page's own frost switch.
        progressiveBlur = true,
        backdrop = glassBackdrop,
        largeTitle = largeTitle,
        subtitle = subtitle,
        scrollBehavior = scrollBehavior,
        // The insets ride on contentModifier instead, so the glass can extend under the status bar.
        defaultWindowInsetsPadding = false,
        centerObstructionStart = LocalRailCenterObstructionStart.current(),
        titleAlpha = LocalRailTitleAlpha.current,
        navigationIcon = navigationIcon,
        actions = actions,
        bottomContent = bottomContent,
    )
}
