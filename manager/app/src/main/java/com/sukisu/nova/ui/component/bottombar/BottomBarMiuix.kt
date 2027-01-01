package com.sukisu.nova.ui.component.bottombar

import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Cottage
import androidx.compose.material.icons.rounded.Extension
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.sukisu.nova.Natives
import com.sukisu.nova.ui.LocalMainPagerState
import com.sukisu.nova.ui.component.FloatingBottomBar
import com.sukisu.nova.ui.component.FloatingBottomBarItem
import com.sukisu.nova.ui.theme.LocalEnableFloatingBottomBar
import com.sukisu.nova.ui.util.CustomTextKey
import com.sukisu.nova.ui.util.customText
import com.sukisu.nova.ui.util.rememberBackdropWithAppBackground
import top.yukonga.miuix.kmp.basic.Badge
import top.yukonga.miuix.kmp.basic.BadgedBox
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.blur.Backdrop
import top.yukonga.miuix.kmp.blur.LayerBackdrop
import top.yukonga.miuix.kmp.material.isRuntimeShaderSupported
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.theme.LocalContentColor as MiuixLocalContentColor

@Composable
fun BottomBarMiuix(
    blurBackdrop: LayerBackdrop?,
    backdrop: Backdrop,
    navigationBadge: NavigationBadgeState,
    modifier: Modifier,
) {
    val fullFeatured = Natives.isFullFeatured()
    if (!fullFeatured) return

    val mainState = LocalMainPagerState.current
    val enableFloatingBottomBar = LocalEnableFloatingBottomBar.current

    val bottomBarIcons = rememberBottomBarIconPaths()
    val items = BottomBarDestination.entries.map { destination ->
        Triple(
            destination,
            customText(destination.textKey),
            bottomBarIcons[destination.key],
        )
    }
    // The bars sit in their own bottom slot, so a tap that misses a destination must not reach the
    // page behind it.
    val guardedModifier = modifier.pointerInput(Unit) {
        detectTapGestures { }
    }
    // Both bars sample this capture. Stacking the wallpaper sources under the page layer is what
    // keeps the glass correct over a custom background and over a dynamic wallpaper.
    val glassBackdrop = rememberBackdropWithAppBackground(blurBackdrop)
    if (!enableFloatingBottomBar) {
        // Docked: a single glass capsule, centred and capped, with the page scrolling under it.
        GlassDockMiuix(
            items = items.mapIndexed { index, (destination, label, iconPath) ->
                GlassDockItem(
                    icon = destination.icon,
                    iconPath = iconPath,
                    label = label,
                    contentDescription = label,
                    badge = rememberNavigationBadge(index, navigationBadge),
                )
            },
            selectedIndex = mainState.selectedPage,
            onSelect = { mainState.animateToPage(it) },
            backdrop = glassBackdrop?.takeIf { isRuntimeShaderSupported() },
            modifier = guardedModifier
                .padding(horizontal = 24.dp)
                .widthIn(max = 400.dp),
        )
    } else {
        // Floating: the pill with the sliding, scaled indicator.
        val bottomPadding = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
            .let { inset -> if (inset != 0.dp) 8.dp + inset else 28.dp }
        FloatingBottomBar(
            modifier = guardedModifier
                .padding(start = 28.dp, end = 28.dp, bottom = bottomPadding),
            selectedIndex = mainState.selectedPage,
            onSelected = { mainState.animateToPage(it) },
            backdrop = glassBackdrop ?: backdrop,
            tabsCount = items.size,
            isBlurEnabled = isRuntimeShaderSupported(),
        ) { activateTab ->
            items.forEachIndexed { index, (destination, label, iconPath) ->
                FloatingBottomBarItem(
                    selected = mainState.selectedPage == index,
                    onClick = {
                        activateTab(index)
                    },
                    modifier = Modifier.defaultMinSize(minWidth = 76.dp)
                ) {
                    // Icon and label take LocalContentColor so the FloatingBottomBar backdrop copy
                    // can recolor them to the accent tone inside the indicator pill.
                    val badge = navigationBadgeFor(index, navigationBadge, floating = true)
                    val icon: @Composable () -> Unit = {
                        BottomBarIconContent(
                            icon = destination.icon,
                            iconPath = iconPath,
                            contentDescription = label,
                            tint = MiuixLocalContentColor.current,
                        )
                    }
                    if (badge != null) {
                        BadgedBox(badge = { badge() }) { icon() }
                    } else {
                        icon()
                    }
                    Text(
                        text = label,
                        fontSize = 11.sp,
                        lineHeight = 14.sp,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Visible
                    )
                }
            }
        }
    }
}

enum class BottomBarDestination(
    val textKey: CustomTextKey,
    val icon: ImageVector,
    val key: String,
) {
    Home(CustomTextKey.PAGE_HOME, Icons.Rounded.Cottage, "home"),
    SuperUser(CustomTextKey.PAGE_SUPERUSER, Icons.Rounded.Security, "superuser"),
    Module(CustomTextKey.PAGE_MODULES, Icons.Rounded.Extension, "module"),
    Setting(CustomTextKey.PAGE_SETTINGS, Icons.Rounded.Settings, "setting")
}

@Composable
internal fun rememberNavigationBadge(index: Int, state: NavigationBadgeState): (@Composable () -> Unit)? {
    if (index != BottomBarDestination.SuperUser.ordinal && index != BottomBarDestination.Module.ordinal) return null
    val currentState by rememberUpdatedState(state)
    return remember(index) { { navigationBadgeFor(index, currentState)?.invoke() } }
}

internal fun navigationBadgeFor(
    index: Int,
    state: NavigationBadgeState,
    floating: Boolean = false,
): (@Composable () -> Unit)? {
    val badge = badgeFor(index, state) ?: return null
    return when (badge.tone) {
        BadgeTone.Alert -> {
            {
                Badge {
                    Text(badge.count.toString())
                }
            }
        }

        BadgeTone.Accent -> {
            {
                Badge(
                    containerColor = if (floating) MiuixTheme.colorScheme.primaryContainer else MiuixTheme.colorScheme.primary,
                    contentColor = if (floating) MiuixTheme.colorScheme.onPrimaryContainer else MiuixTheme.colorScheme.onPrimary,
                ) {
                    Text(badge.count.toString())
                }
            }
        }
    }
}
