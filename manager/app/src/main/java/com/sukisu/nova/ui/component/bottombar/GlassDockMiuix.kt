package com.sukisu.nova.ui.component.bottombar

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.CornerSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.changedToUp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.BadgedBox
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.blur.Backdrop
import top.yukonga.miuix.kmp.glass.GlassMotion
import top.yukonga.miuix.kmp.glass.GlassNavigationBarDefaults
import top.yukonga.miuix.kmp.glass.glassPanel
import top.yukonga.miuix.kmp.glass.glassPressScale
import top.yukonga.miuix.kmp.material.GlassDefaults
import top.yukonga.miuix.kmp.material.GlassShape
import top.yukonga.miuix.kmp.material.GlassShadows
import top.yukonga.miuix.kmp.material.isRuntimeShaderSupported
import top.yukonga.miuix.kmp.theme.MiuixTheme
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * One destination of a [GlassDockMiuix].
 *
 * [iconPath] is the appearance setting's custom image; when it points at a real file the dock
 * draws that image instead of [icon], so the bar keeps following the custom icon setting while
 * still using the glass capsule Miuix paints for its own navigation bar.
 */
@Immutable
data class GlassDockItem(
    val icon: ImageVector,
    val iconPath: String?,
    val label: String,
    val contentDescription: String? = null,
    val badge: (@Composable () -> Unit)? = null,
)

/**
 * The floating Miuix navigation bar: a glass capsule with a sliding indicator, laid out like
 * `GlassNavigationBar` but drawing [BottomBarIconContent] so custom icons work.
 *
 * [backdrop] is the page capture supplied by the caller; it is expected to already have the
 * wallpaper sources stacked underneath (see `rememberBackdropWithAppBackground`), which is what
 * keeps the glass correct over a custom background and over a dynamic wallpaper. Passing `null`
 * drops the sampling and fills the capsule with the surface container colour, exactly like the
 * library bar does.
 *
 * The bar fills the width it is given and only owns the bottom inset; the caller keeps the
 * horizontal margin and the maximum width, so the dock and the page share one geometry.
 *
 * [visible] hides the bar the way the library does: the whole capsule shrinks, fades and blurs
 * away as one piece, and comes back after a short delay instead of popping in.
 */
@Composable
fun GlassDockMiuix(
    items: List<GlassDockItem>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    backdrop: Backdrop?,
    modifier: Modifier = Modifier,
    visible: Boolean = true,
) {
    if (items.isEmpty()) return
    val index = selectedIndex.coerceIn(0, items.lastIndex)
    val density = LocalDensity.current
    val layoutDirection = LocalLayoutDirection.current
    val scope = rememberCoroutineScope()
    val surfaceContainer = MiuixTheme.colorScheme.surfaceContainer
    val selectedColor = MiuixTheme.colorScheme.primary
    val unselectedColor = MiuixTheme.colorScheme.onBackground
    val shape = remember {
        GlassShape(CornerSize(50), CornerSize(50), CornerSize(50), CornerSize(50))
    }
    val capsule = remember { RoundedCornerShape(percent = 50) }
    val height = GlassNavigationBarDefaults.Height

    val contentInset = with(density) { GlassNavigationBarDefaults.ContentPaddingHorizontal.toPx() }
    val overhang = with(density) { GlassNavigationBarDefaults.IndicatorOverhang.toPx() }

    var barWidthPx by remember { mutableIntStateOf(0) }
    var pressedIndex by remember { mutableIntStateOf(-1) }
    var dragging by remember { mutableStateOf(false) }
    var settleGeneration by remember { mutableIntStateOf(0) }
    val left = remember { Animatable(0f) }
    val right = remember { Animatable(0f) }

    val slotWidth = if (barWidthPx > 0) {
        ((barWidthPx - contentInset * 2f) / items.size).coerceAtLeast(0f)
    } else {
        0f
    }

    // Show/hide: one transform over the whole capsule, so the bar leaves and returns as a unit.
    val showScale = remember { Animatable(if (visible) 1f else GlassMotion.NAV_HIDE_SCALE) }
    var interactionEnabled by remember { mutableStateOf(visible) }
    LaunchedEffect(visible) {
        if (visible) {
            interactionEnabled = true
            delay(GlassMotion.NAV_SHOW_DELAY_MS)
            showScale.animateTo(1f, GlassMotion.navShowHide())
        } else {
            showScale.animateTo(GlassMotion.NAV_HIDE_SCALE, GlassMotion.navShowHide())
            interactionEnabled = false
        }
    }

    fun animateIndicator(
        newLeft: Float,
        newRight: Float,
        leftSpring: SpringSpec<Float> = GlassMotion.edgeSpring(newLeft <= left.value),
        rightSpring: SpringSpec<Float> = GlassMotion.edgeSpring(newLeft > left.value),
    ) {
        if (left.targetValue == newLeft && right.targetValue == newRight) return
        // Shared springs keep their velocity when the target changes mid-drag.
        scope.launch { left.animateTo(newLeft, leftSpring) }
        scope.launch { right.animateTo(newRight, rightSpring) }
    }

    // Settle on the selected destination once the bar has a width, and again after a drag ends.
    LaunchedEffect(index, settleGeneration, items.size, contentInset, overhang, barWidthPx) {
        if (dragging || slotWidth <= 0f) return@LaunchedEffect
        val targetLeft = contentInset - overhang + index * slotWidth
        val targetRight = contentInset + overhang + (index + 1) * slotWidth
        if (right.value <= left.value) {
            left.snapTo(targetLeft)
            right.snapTo(targetRight)
        } else {
            animateIndicator(targetLeft, targetRight)
        }
    }

    val onSelectState by rememberUpdatedState(onSelect)
    // The dock lives on the bottom edge, so it owns the navigation bar inset itself; the caller
    // only places it horizontally.
    val indicatorRest = GlassNavigationBarDefaults.indicatorColor()
    val indicatorPressed = GlassNavigationBarDefaults.indicatorPressedColor()
    val indicatorHeight = GlassNavigationBarDefaults.Height -
        GlassNavigationBarDefaults.IndicatorPaddingVertical * 2
    // A press also squeezes the indicator, not just recolours it: the library treats the indicator
    // as a physical surface, so the fill springs in on press and relaxes on release.
    val pressedIndicator = pressedIndex >= 0
    val indicatorFill by animateColorAsState(
        targetValue = if (pressedIndicator) indicatorPressed else indicatorRest,
        animationSpec = if (pressedIndicator) {
            GlassMotion.navPressEnter()
        } else {
            GlassMotion.navPressExit()
        },
        label = "dockIndicator",
    )
    val indicatorScale by animateFloatAsState(
        targetValue = if (pressedIndicator) {
            glassPressScale(with(density) { indicatorHeight.toPx() }, density.density)
        } else {
            1f
        },
        animationSpec = if (pressedIndicator) GlassMotion.pressDown() else GlassMotion.pressUp(),
        label = "dockIndicatorPress",
    )
    val bottomInset = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val bottomPadding = if (bottomInset != 0.dp) 8.dp + bottomInset else 28.dp

    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(bottom = bottomPadding)
            .heightIn(min = height)
            .graphicsLayer {
                val show = showScale.value
                val visibility = ((show - GlassMotion.NAV_HIDE_SCALE) /
                    (1f - GlassMotion.NAV_HIDE_SCALE)).coerceIn(0f, 1f)
                scaleX = show
                scaleY = show
                alpha = visibility
                val blurPx = ((1f - visibility) * GlassMotion.NAV_HIDE_BLUR_DP).dp.toPx()
                renderEffect = if (blurPx > 0.5f) {
                    BlurEffect(blurPx, blurPx, TileMode.Decal)
                } else {
                    null
                }
            }
            .glassPanel(
                backdrop = backdrop,
                shape = shape,
                style = GlassDefaults.Style,
                material = GlassNavigationBarDefaults.material(),
                stroke = GlassNavigationBarDefaults.stroke(),
                shadow = GlassShadows.Float,
                shading = false,
                fallback = if (backdrop == null || !isRuntimeShaderSupported()) {
                    Modifier
                        .clip(shape)
                        .background(surfaceContainer)
                } else {
                    null
                },
            )
            .onSizeChanged { barWidthPx = it.width }
            .then(
                if (interactionEnabled) {
                    Modifier.pointerInput(
                        items.size,
                        contentInset,
                        slotWidth,
                        overhang,
                        layoutDirection,
                    ) {
                        if (slotWidth <= 0f) return@pointerInput
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false)
                            val selectionWidth = size.width.toFloat()
                            val travelStart = contentInset - overhang
                            if (selectionWidth <= contentInset * 2f) return@awaitEachGesture
                            val chipWidth = slotWidth + overhang * 2f
                            val maxLeft = (selectionWidth - chipWidth).coerceAtLeast(travelStart)

                            fun logical(x: Float) =
                                if (layoutDirection == LayoutDirection.Rtl) selectionWidth - x else x

                            fun indexAt(x: Float): Int =
                                ((logical(x) - contentInset) / slotWidth)
                                    .toInt()
                                    .coerceIn(0, items.lastIndex)

                            val downX = logical(down.position.x)
                            var selectionX = downX
                            var current = indexAt(down.position.x)
                            pressedIndex = current
                            dragging = true
                            val pressedLeft = travelStart + current * slotWidth
                            animateIndicator(
                                pressedLeft,
                                pressedLeft + chipWidth,
                                GlassMotion.edgeSpring(true),
                                GlassMotion.edgeSpring(false),
                            )
                            var grabOffset = Float.NaN
                            try {
                                while (true) {
                                    val event = awaitPointerEvent()
                                    val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                    if (change.isConsumed) break
                                    if (!change.pressed) {
                                        if (change.changedToUp()) {
                                            change.consume()
                                            onSelectState(current)
                                        }
                                        break
                                    }
                                    val pointerDelta = change.position.x - change.previousPosition.x
                                    val delta = if (layoutDirection == LayoutDirection.Rtl) {
                                        -pointerDelta
                                    } else {
                                        pointerDelta
                                    }
                                    selectionX += delta
                                    if (grabOffset.isNaN()) {
                                        if (abs(selectionX - downX) < viewConfiguration.touchSlop) {
                                            pressedIndex = indexAt(change.position.x)
                                            continue
                                        }
                                        // Follow the finger, not the unfinished animation.
                                        grabOffset = downX - pressedLeft
                                    }
                                    val x = logical(change.position.x)
                                    val chipLeft = (x - grabOffset).coerceIn(travelStart, maxLeft)
                                    val next = indexAt(change.position.x)
                                    val target = dockDragTarget(
                                        left = chipLeft,
                                        width = chipWidth,
                                        minLeft = travelStart,
                                        maxRight = selectionWidth,
                                        delta = delta,
                                        changedItem = next != current,
                                    )
                                    animateIndicator(
                                        target.left,
                                        target.right,
                                        target.leftSpring,
                                        target.rightSpring,
                                    )
                                    current = next
                                    pressedIndex = next
                                    change.consume()
                                }
                            } finally {
                                pressedIndex = -1
                                dragging = false
                                settleGeneration++
                            }
                        }
                    }
                } else {
                    Modifier
                },
            ),
        contentAlignment = Alignment.Center,
    ) {
        // The indicator is measured per frame from the two animated edges and clamped to the bar,
        // so it slides, stretches and squeezes without leaving the capsule.
        Box(
            modifier = Modifier
                .padding(vertical = GlassNavigationBarDefaults.IndicatorPaddingVertical)
                .layout { measurable, constraints ->
                    val bounds = dockIndicatorBounds(
                        left = left.value,
                        right = right.value,
                        containerWidth = constraints.maxWidth.toFloat(),
                        inset = contentInset - overhang,
                    )
                    val start = bounds.first.roundToInt()
                    val width = (bounds.second.roundToInt() - start).coerceAtLeast(0)
                    val placeable = measurable.measure(
                        constraints.copy(minWidth = width, maxWidth = width),
                    )
                    layout(constraints.maxWidth, placeable.height) {
                        placeable.placeRelative(IntOffset(start, 0))
                    }
                }
                .graphicsLayer {
                    scaleX = indicatorScale
                    scaleY = indicatorScale
                }
                .clip(capsule)
                .drawBehind { drawRect(indicatorFill) },
        )

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .selectableGroup()
                .padding(horizontal = GlassNavigationBarDefaults.ContentPaddingHorizontal),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            items.forEachIndexed { position, item ->
                val selected = position == index
                val tint by animateColorAsState(
                    targetValue = if (selected) selectedColor else unselectedColor,
                    animationSpec = GlassMotion.navContent(),
                    label = "dockTint",
                )
                val pressAlpha by animateFloatAsState(
                    targetValue = if (pressedIndex == position) {
                        GlassNavigationBarDefaults.PressedAlpha
                    } else {
                        1f
                    },
                    animationSpec = GlassMotion.navContentFloat(),
                    label = "dockPress",
                )
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = height)
                        .graphicsLayer { alpha = pressAlpha }
                        // No selectable/clickable here on purpose: the bar's own gesture already
                        // turns a tap into a selection, and an inner clickable would both fire a
                        // second time and paint the theme's ripple over the glass capsule. The
                        // library exposes only semantics + focus, so match that.
                        .then(
                            if (interactionEnabled) {
                                Modifier
                                    .semantics(mergeDescendants = true) {
                                        role = Role.Tab
                                        this.selected = selected
                                        (item.contentDescription ?: item.label).let {
                                            contentDescription = it
                                        }
                                        onClick {
                                            onSelectState(position)
                                            true
                                        }
                                    }
                                    .onKeyEvent { event ->
                                        val activationKey = event.key == Key.Enter ||
                                            event.key == Key.NumPadEnter ||
                                            event.key == Key.Spacebar
                                        if (activationKey) {
                                            if (event.type == KeyEventType.KeyUp) {
                                                onSelectState(position)
                                            }
                                            true
                                        } else {
                                            false
                                        }
                                    }
                                    .focusable()
                            } else {
                                Modifier.clearAndSetSemantics { }
                            },
                        )
                        .padding(
                            horizontal = GlassNavigationBarDefaults.IndicatorOverhang,
                            vertical = GlassNavigationBarDefaults.ContentPaddingVertical,
                        ),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(
                        GlassNavigationBarDefaults.LabelSpacing,
                    ),
                ) {
                    val icon: @Composable () -> Unit = {
                        BottomBarIconContent(
                            icon = item.icon,
                            iconPath = item.iconPath,
                            // The label below is the visible caption, so the icon keeps the
                            // destination's own description for screen readers only when given.
                            contentDescription = item.contentDescription,
                            tint = tint,
                            size = GlassNavigationBarDefaults.IconSize,
                        )
                    }
                    if (item.badge != null) {
                        BadgedBox(badge = { item.badge.invoke() }) { icon() }
                    } else {
                        icon()
                    }
                    Text(
                        text = item.label,
                        color = tint,
                        fontSize = with(density) { GlassNavigationBarDefaults.LabelSize.toSp() },
                        textAlign = TextAlign.Center,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

/** Raw indicator edges a drag asks for, before they are clamped to the bar. */
private class DockDragTarget(
    val left: Float,
    val right: Float,
    val leftSpring: SpringSpec<Float>,
    val rightSpring: SpringSpec<Float>,
)

/**
 * Turns the finger position into the two indicator edges.
 *
 * While the finger stays on one destination the trailing edge trails behind by a capped distance,
 * which is what stretches the capsule during a drag; crossing into another destination drops the
 * stretch and springs both edges onto the new slot.
 */
private fun dockDragTarget(
    left: Float,
    width: Float,
    minLeft: Float,
    maxRight: Float,
    delta: Float,
    changedItem: Boolean,
): DockDragTarget {
    val start = left.coerceIn(minLeft, (maxRight - width).coerceAtLeast(minLeft))
    val end = start + width
    // The trail cap is deliberately not density scaled, like the library.
    val trail = if (changedItem) 0f else (abs(delta) * 4f).coerceAtMost(60f)
    return DockDragTarget(
        left = if (delta > 0f && end < maxRight) start - trail else start,
        right = if (delta < 0f && start > minLeft) end + trail else end,
        leftSpring = if (changedItem) {
            GlassMotion.edgeSpring(delta < 0f)
        } else {
            GlassMotion.navDragFollow()
        },
        rightSpring = if (changedItem) {
            GlassMotion.edgeSpring(delta > 0f)
        } else {
            GlassMotion.navDragFollow()
        },
    )
}

/** Clamps rendered edges to the bar so the capsule never draws outside it. */
private fun dockIndicatorBounds(
    left: Float,
    right: Float,
    containerWidth: Float,
    inset: Float,
): Pair<Float, Float> {
    val min = inset.coerceIn(0f, containerWidth.coerceAtLeast(0f) / 2f)
    val max = (containerWidth - inset.coerceAtLeast(0f)).coerceAtLeast(min)
    val start = left.coerceIn(min, max)
    return start to right.coerceIn(start, max)
}
