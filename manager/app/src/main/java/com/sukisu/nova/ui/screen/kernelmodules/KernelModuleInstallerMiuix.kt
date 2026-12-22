package com.sukisu.nova.ui.screen.kernelmodules

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.add
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.Search
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.sukisu.nova.R
import com.sukisu.nova.ui.component.WarningLevel
import com.sukisu.nova.ui.component.miuix.AppCard
import com.sukisu.nova.ui.component.rememberControlledTextFieldState
import com.sukisu.nova.ui.component.miuix.AppScaffold
import com.sukisu.nova.ui.component.miuix.TopAppBar
import com.sukisu.nova.ui.component.miuix.WarningCard
import com.sukisu.nova.ui.component.statustag.StatusTag
import com.sukisu.nova.ui.theme.LocalBackgroundImagePath
import com.sukisu.nova.ui.theme.LocalEnableBlur
import com.sukisu.nova.ui.util.BlurredBar
import com.sukisu.nova.ui.util.CustomTextKey
import com.sukisu.nova.ui.util.customText
import com.sukisu.nova.ui.util.rememberBlurBackdrop
import com.sukisu.nova.ui.util.vermagicKmi
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.CircularProgressIndicator
import top.yukonga.miuix.kmp.basic.FloatingActionButton
import top.yukonga.miuix.kmp.basic.HorizontalDivider
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.blur.layerBackdrop
import top.yukonga.miuix.kmp.glass.GlassIconButton
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.symbol.toImageVector
import top.yukonga.miuix.kmp.icon.symbol.Back
import top.yukonga.miuix.kmp.icon.symbol.ExpandLess
import top.yukonga.miuix.kmp.icon.symbol.ExpandMore1
import top.yukonga.miuix.kmp.icon.symbol.Refresh
import top.yukonga.miuix.kmp.overlay.OverlayDialog
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.preference.OverlayDropdownPreference
import top.yukonga.miuix.kmp.preference.SwitchPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme.colorScheme
import top.yukonga.miuix.kmp.theme.MiuixTheme.textStyles
import top.yukonga.miuix.kmp.utils.overScrollVertical
import top.yukonga.miuix.kmp.utils.scrollEndHaptic

private val KmodLoadMethods = listOf(
    KmodLoadMethod.KSUD,
    KmodLoadMethod.SYSTEM,
    KmodLoadMethod.CUSTOM,
)

private val KmodBootStages = listOf(
    KmodBootStage.OFF,
    KmodBootStage.POST_FS_DATA,
    KmodBootStage.SERVICE,
)

@Composable
internal fun KernelModuleInstallerMiuix(
    state: KernelModuleInstallerUiState,
    actions: KernelModuleInstallerActions,
) {
    val scrollBehavior = MiuixScrollBehavior()
    val hasCustomBackground = LocalBackgroundImagePath.current.isNotEmpty()
    val enableBlur = LocalEnableBlur.current
    val backdrop = rememberBlurBackdrop(enableBlur)
    val blurActive = backdrop != null
    val barColor = if (blurActive || hasCustomBackground) Color.Transparent else colorScheme.surface

    AppScaffold(
        topBar = {
            BlurredBar(backdrop) {
                TopAppBar(
                    title = customText(CustomTextKey.PAGE_KERNEL_MODULES),
                    color = barColor,
                    navigationIcon = {
                        GlassIconButton(onClick = actions.onBack) {
                            val layoutDirection = LocalLayoutDirection.current
                            Icon(
                                modifier = Modifier.graphicsLayer {
                                    if (layoutDirection == LayoutDirection.Rtl) scaleX = -1f
                                },
                                imageVector = MiuixIcons.Symbol.Back.toImageVector(),
                                contentDescription = null,
                                tint = colorScheme.onBackground,
                            )
                        }
                    },
                    actions = {
                        IconButton(
                            onClick = actions.onRefresh,
                            enabled = !state.isLoading && !state.busy,
                        ) {
                            Icon(
                                imageVector = MiuixIcons.Symbol.Refresh.toImageVector(),
                                contentDescription = stringResource(R.string.refresh),
                                tint = colorScheme.onBackground,
                            )
                        }
                    },
                    scrollBehavior = scrollBehavior,
                )
            }
        },
        floatingActionButton = {
            val installLabel = stringResource(R.string.install)
            FloatingActionButton(
                modifier = Modifier
                    .padding(bottom = 20.dp, end = 20.dp)
                    .alpha(if (state.busy || state.snapshot == null) 0.5f else 1f),
                shadowElevation = 0.dp,
                onClick = { if (!state.busy) actions.onInstall() },
                content = {
                    Icon(
                        imageVector = Icons.Rounded.Add,
                        contentDescription = installLabel,
                        modifier = Modifier.size(40.dp),
                        tint = colorScheme.onPrimary,
                    )
                },
            )
        },
        contentWindowInsets = WindowInsets.systemBars.add(WindowInsets.displayCutout)
            .only(WindowInsetsSides.Horizontal),
    ) { padding ->
        when (val snapshot = state.snapshot) {
            null if state.isLoading -> {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(padding),
                    contentAlignment = Alignment.Center,
                ) {
                    CircularProgressIndicator()
                }
            }

            null -> {
                ErrorStateMiuix(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(padding),
                    onRetry = actions.onRefresh,
                )
            }

            else -> {
                LazyColumn(
                    modifier = Modifier
                        .then(if (backdrop != null) Modifier.layerBackdrop(backdrop) else Modifier)
                        .fillMaxHeight()
                        .scrollEndHaptic()
                        .overScrollVertical()
                        .nestedScroll(scrollBehavior.nestedScrollConnection)
                        .padding(horizontal = 12.dp),
                    contentPadding = padding,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    overscrollEffect = null,
                ) {
                    item(key = "overview") {
                        OverviewCardMiuix(snapshot)
                    }

                    item(key = "search") {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            val queryFieldState = rememberControlledTextFieldState(
                                state.query,
                                actions.onSearchQueryChange,
                            )
                            TextField(
                                state = queryFieldState,
                                label = stringResource(R.string.kmod_search),
                                modifier = Modifier.weight(1f),
                                lineLimits = TextFieldLineLimits.SingleLine,
                                useLabelAsPlaceholder = state.query.isEmpty(),
                                leadingIcon = {
                                    Icon(
                                        imageVector = Icons.Rounded.Search,
                                        contentDescription = null,
                                        tint = colorScheme.onSurfaceVariantSummary,
                                    )
                                },
                            )
                            if (state.query.isNotEmpty()) {
                                IconButton(onClick = actions.onClearSearch) {
                                    Icon(
                                        imageVector = Icons.Rounded.Close,
                                        contentDescription = stringResource(R.string.kmod_search_clear),
                                        tint = colorScheme.onSurface,
                                    )
                                }
                            }
                        }
                    }

                    if (!snapshot.depAvailable) {
                        item(key = "dep-notice") {
                            WarningCard(
                                message = stringResource(R.string.kmod_dependency_unavailable),
                                modifier = Modifier.fillMaxWidth(),
                                level = WarningLevel.Notice,
                            )
                        }
                    }

                    if (!snapshot.manifestReadable) {
                        item(key = "manifest-notice") {
                            WarningCard(
                                message = stringResource(R.string.kmod_manifest_unreadable),
                                modifier = Modifier.fillMaxWidth(),
                                level = WarningLevel.Notice,
                            )
                        }
                    }

                    if (state.failed) {
                        item(key = "error-banner") {
                            WarningCard(
                                message = stringResource(R.string.kmod_load_failed),
                                modifier = Modifier.fillMaxWidth(),
                                level = WarningLevel.Error,
                            )
                        }
                    }

                    if (state.managed.isEmpty()) {
                        item(key = "empty") {
                            EmptyCardMiuix(onInstall = actions.onInstall)
                        }
                    } else {
                        item(key = "managed-title") {
                            SmallTitle(
                                text = stringResource(R.string.kmod_section_managed),
                                modifier = Modifier.padding(top = 4.dp),
                                insideMargin = PaddingValues(start = 16.dp, bottom = 8.dp),
                            )
                        }
                        items(state.visibleManaged, key = { it.entry.name }) { item ->
                            ManagedCardMiuix(
                                item = item,
                                snapshot = snapshot,
                                graph = state.graph,
                                expanded = item.entry.name in state.expanded,
                                busy = state.busy,
                                onToggle = { actions.onToggleExpanded(item.entry.name) },
                                actions = actions,
                            )
                        }
                        if (state.visibleManaged.isEmpty()) {
                            item(key = "managed-search-empty") {
                                Text(
                                    text = stringResource(R.string.kmod_search_empty, state.query),
                                    modifier = Modifier.padding(horizontal = 16.dp),
                                    style = textStyles.body2,
                                    color = colorScheme.onSurfaceVariantSummary,
                                )
                            }
                        }
                    }

                    if (state.selfModules.isNotEmpty()) {
                        item(key = "self-title") {
                            SmallTitle(
                                text = stringResource(R.string.kmod_section_self),
                                modifier = Modifier.padding(top = 4.dp),
                                insideMargin = PaddingValues(start = 16.dp, bottom = 8.dp),
                            )
                        }
                        items(state.selfModules, key = { "self-${it.module.name}" }) { item ->
                            SelfCardMiuix(
                                item = item,
                                busy = state.busy,
                                onRemove = { actions.onRemoveSelf(item.module.name) },
                            )
                        }
                    }

                    if (state.visibleBlocked.isNotEmpty()) {
                        item(key = "blocked-title") {
                            SmallTitle(
                                text = stringResource(R.string.kmod_section_blocked),
                                modifier = Modifier.padding(top = 4.dp),
                                insideMargin = PaddingValues(start = 16.dp, bottom = 8.dp),
                            )
                        }
                        item(key = "blocked-card") {
                            BlockedCardMiuix(
                                names = state.visibleBlocked,
                                source = state.blockedSource,
                                sukisuBlocked = state.sukisuBlocked,
                            )
                        }
                    }

                    if (state.unmanaged.isNotEmpty()) {
                        item(key = "unmanaged-header") {
                            UnmanagedHeaderMiuix(
                                count = state.unmanaged.size,
                                expanded = state.unmanagedExpanded,
                                onToggle = actions.onToggleUnmanagedSection,
                            )
                        }
                        if (state.unmanagedExpanded) {
                            if (state.hiddenSystemUnmanaged > 0) {
                                item(key = "unmanaged-system-toggle") {
                                    AppCard(modifier = Modifier.fillMaxWidth()) {
                                        SwitchPreference(
                                            title = stringResource(
                                                R.string.kmod_unmanaged_show_system,
                                            ),
                                            summary = stringResource(
                                                R.string.kmod_unmanaged_system_hidden,
                                                state.hiddenSystemUnmanaged,
                                            ),
                                            checked = state.showSystemUnmanaged,
                                            onCheckedChange = {
                                                actions.onToggleSystemUnmanaged()
                                            },
                                        )
                                    }
                                }
                            }
                            if (state.visibleUnmanaged.isEmpty()) {
                                item(key = "unmanaged-empty") {
                                    Text(
                                        text = if (state.query.isNotBlank()) {
                                            stringResource(R.string.kmod_search_empty, state.query)
                                        } else {
                                            stringResource(R.string.kmod_unmanaged_only_system)
                                        },
                                        modifier = Modifier.padding(horizontal = 16.dp),
                                        style = textStyles.body2,
                                        color = colorScheme.onSurfaceVariantSummary,
                                    )
                                }
                            }
                            items(
                                state.visibleUnmanaged,
                                key = { "unmanaged-${it.module.name}" },
                            ) { item ->
                                UnmanagedCardMiuix(
                                    item = item,
                                    graph = state.graph,
                                    expanded = item.module.name in state.expandedUnmanaged,
                                    busy = state.busy,
                                    onToggle = {
                                        actions.onToggleUnmanagedItem(item.module.name)
                                    },
                                    actions = actions,
                                )
                            }
                        }
                    }

                    item(key = "bottom-inset") {
                        Spacer(
                            Modifier.height(
                                WindowInsets.navigationBars
                                    .asPaddingValues()
                                    .calculateBottomPadding() + 4.dp,
                            ),
                        )
                    }
                }
            }
        }
    }

    state.editor?.let { editor ->
        MiuixEditorDialog(
            editor = editor,
            snapshot = state.snapshot,
            actions = actions,
        )
    }
}

@Composable
private fun OverviewCardMiuix(snapshot: KmodSnapshot) {
    val loadedCount = snapshot.manifest.modules.count { it.name in snapshot.loaded }
    AppCard(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 12.dp),
        insideMargin = PaddingValues(20.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(52.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(colorScheme.primaryContainer),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.Memory,
                    contentDescription = null,
                    modifier = Modifier.size(26.dp),
                    tint = colorScheme.onPrimaryContainer,
                )
            }
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = stringResource(
                        R.string.kmod_overview_count,
                        snapshot.manifest.modules.size,
                        loadedCount,
                    ),
                    style = textStyles.title2,
                    color = colorScheme.onSurface,
                )
                if (snapshot.kernelRelease.isNotBlank()) {
                    Text(
                        text = stringResource(R.string.kmod_overview_kernel, snapshot.kernelRelease),
                        style = textStyles.body2,
                        color = colorScheme.onSurfaceVariantSummary,
                    )
                    vermagicKmi(snapshot.kernelRelease)?.let { kmi ->
                        Text(
                            text = stringResource(R.string.kmod_overview_kmi, kmi),
                            style = textStyles.body2,
                            color = colorScheme.onSurfaceVariantSummary,
                        )
                    }
                }
                val ksud = snapshot.ksudPath
                if (ksud != null) {
                    Text(
                        text = stringResource(R.string.kmod_overview_ksud, ksud),
                        style = textStyles.body2,
                        color = colorScheme.onSurfaceVariantSummary,
                        fontFamily = FontFamily.Monospace,
                    )
                } else {
                    Text(
                        text = stringResource(R.string.kmod_overview_ksud_missing),
                        style = textStyles.body2,
                        color = colorScheme.error,
                    )
                }
                Text(
                    text = stringResource(R.string.kmod_overview_storage, KMOD_DIR),
                    style = textStyles.body2,
                    color = colorScheme.onSurfaceVariantSummary,
                    fontFamily = FontFamily.Monospace,
                )
            }
        }
    }
}

@Composable
private fun EmptyCardMiuix(onInstall: () -> Unit) {
    AppCard(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(
                imageVector = Icons.Rounded.Memory,
                contentDescription = null,
                modifier = Modifier.size(40.dp),
                tint = colorScheme.onSurfaceVariantSummary,
            )
            Text(
                text = stringResource(R.string.kmod_empty_title),
                style = textStyles.title3,
            )
            Text(
                text = stringResource(R.string.kmod_empty_summary),
                style = textStyles.body2,
                color = colorScheme.onSurfaceVariantSummary,
                textAlign = TextAlign.Center,
            )
            TextButton(
                text = stringResource(R.string.kmod_install_first),
                onClick = onInstall,
                colors = ButtonDefaults.textButtonColorsPrimary(),
            )
        }
    }
}

@Composable
private fun ManagedCardMiuix(
    item: KmodManagedItem,
    snapshot: KmodSnapshot,
    graph: KmodDependencyGraph?,
    expanded: Boolean,
    busy: Boolean,
    onToggle: () -> Unit,
    actions: KernelModuleInstallerActions,
) {
    val loaded = item.loaded
    val statusLabel = when {
        !item.filePresent -> stringResource(R.string.kmod_status_missing_file)
        loaded -> stringResource(R.string.kmod_status_loaded)
        else -> stringResource(R.string.kmod_status_unloaded)
    }
    val statusBackground = when {
        !item.filePresent -> colorScheme.errorContainer
        loaded -> colorScheme.secondaryContainer
        else -> colorScheme.surfaceContainerHigh
    }
    val statusContent = when {
        !item.filePresent -> colorScheme.onErrorContainer
        loaded -> colorScheme.onSecondaryContainer
        else -> colorScheme.onSurfaceContainerHigh
    }

    AppCard(modifier = Modifier.fillMaxWidth()) {
        BasicComponent(
            title = item.entry.name,
            summary = kmodManagedSummary(item),
            startAction = { ModuleIconMiuix() },
            endActions = {
                StatusTag(
                    label = statusLabel,
                    backgroundColor = statusBackground,
                    contentColor = statusContent,
                )
                Spacer(Modifier.width(6.dp))
                Icon(
                    imageVector = if (expanded) MiuixIcons.Symbol.ExpandLess.toImageVector() else MiuixIcons.Symbol.ExpandMore1.toImageVector(),
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                    tint = colorScheme.onSurfaceVariantActions,
                )
            },
            onClick = onToggle,
        )
        AnimatedVisibility(
            visible = expanded,
            enter = expandVertically() + fadeIn(),
            exit = shrinkVertically() + fadeOut(),
        ) {
            ManagedDetailsMiuix(
                item = item,
                snapshot = snapshot,
                graph = graph,
                busy = busy,
                actions = actions,
            )
        }
    }
}

@Composable
private fun ManagedDetailsMiuix(
    item: KmodManagedItem,
    snapshot: KmodSnapshot,
    graph: KmodDependencyGraph?,
    busy: Boolean,
    actions: KernelModuleInstallerActions,
) {
    val entry = item.entry
    val declared = graph?.declaredDependencies(entry.name).orEmpty()
    val soft = graph?.softDependencies(entry.name).orEmpty()
    val dependents = graph?.dependents(entry.name).orEmpty()
    val chain = graph?.chainTree(entry.name).orEmpty()
    val loadOrder = graph?.loadOrder(entry.name).orEmpty()

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 16.dp, bottom = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        HorizontalDivider(
            thickness = 0.5.dp,
            color = colorScheme.outline.copy(alpha = 0.5f),
        )
        Text(
            text = stringResource(R.string.kmod_dep_title),
            style = textStyles.footnote1,
            color = colorScheme.onSurfaceVariantSummary,
        )
        if (declared.isEmpty() && soft.isEmpty()) {
            Text(
                text = stringResource(R.string.kmod_dep_none),
                style = textStyles.body2,
                color = colorScheme.onSurfaceVariantSummary,
            )
        } else {
            if (declared.isNotEmpty()) {
                Text(
                    text = stringResource(
                        R.string.kmod_dep_declared,
                        declared.joinToString(", "),
                    ),
                    style = textStyles.body2,
                    color = colorScheme.onSurface,
                )
            }
            if (soft.isNotEmpty()) {
                Text(
                    text = stringResource(R.string.kmod_dep_soft, soft.joinToString(", ")),
                    style = textStyles.body2,
                    color = colorScheme.onSurface,
                )
            }
            if (chain.size > 1) {
                chain.forEach { node ->
                    KmodChainRowMiuix(node)
                }
            }
            if (loadOrder.size > 1) {
                Text(
                    text = stringResource(
                        R.string.kmod_dep_load_order,
                        loadOrder.joinToString(" → "),
                    ),
                    style = textStyles.body2,
                    color = colorScheme.primary,
                )
            }
        }
        if (dependents.isEmpty()) {
            Text(
                text = stringResource(R.string.kmod_dep_dependents_none),
                style = textStyles.body2,
                color = colorScheme.onSurfaceVariantSummary,
            )
        } else {
            Text(
                text = stringResource(
                    R.string.kmod_dep_dependents,
                    dependents.joinToString(", "),
                ),
                style = textStyles.body2,
                color = colorScheme.onSurfaceVariantSummary,
            )
            dependents.forEach { dependent ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = dependent,
                        modifier = Modifier.weight(1f),
                        style = textStyles.body2,
                        fontFamily = FontFamily.Monospace,
                        color = colorScheme.onSurface,
                    )
                    StatusTag(
                        label = stringResource(
                            if (dependent in snapshot.loaded) {
                                R.string.kmod_dep_node_loaded
                            } else {
                                R.string.kmod_dep_node_unloaded
                            },
                        ),
                        backgroundColor = if (dependent in snapshot.loaded) {
                            colorScheme.secondaryContainer
                        } else {
                            colorScheme.surfaceContainerHigh
                        },
                        contentColor = if (dependent in snapshot.loaded) {
                            colorScheme.onSecondaryContainer
                        } else {
                            colorScheme.onSurfaceContainerHigh
                        },
                    )
                }
            }
        }
        item.bootLog?.let { log ->
            Text(
                text = stringResource(R.string.kmod_boot_log_title),
                style = textStyles.footnote1,
                color = colorScheme.onSurfaceVariantSummary,
            )
            Text(
                text = log,
                style = textStyles.footnote2,
                fontFamily = FontFamily.Monospace,
                fontSize = 11.sp,
                color = colorScheme.onSurfaceVariantSummary,
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (item.filePresent) {
                TextButton(
                    text = stringResource(
                        if (item.loaded) R.string.kmod_action_unload else R.string.kmod_action_load,
                    ),
                    onClick = {
                        if (item.loaded) {
                            actions.onUnload(entry.name)
                        } else {
                            actions.onLoad(entry.name)
                        }
                    },
                    enabled = !busy,
                    colors = if (item.loaded) {
                        ButtonDefaults.textButtonColors()
                    } else {
                        ButtonDefaults.textButtonColorsPrimary()
                    },
                )
            }
            TextButton(
                text = stringResource(R.string.kmod_action_edit),
                onClick = { actions.onEdit(entry) },
                enabled = !busy,
            )
            TextButton(
                text = stringResource(R.string.kmod_action_remove),
                onClick = { actions.onRemove(entry.name, true) },
                enabled = !busy,
                colors = ButtonDefaults.textButtonColors(
                    color = Color.Transparent,
                    textColor = colorScheme.error,
                ),
            )
        }
    }
}

@Composable
private fun KmodChainRowMiuix(node: KmodChainNode) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = (node.depth * 14).dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            text = if (node.depth > 0) "↳ ${node.name}" else node.name,
            modifier = Modifier.weight(1f),
            style = textStyles.body2,
            fontFamily = FontFamily.Monospace,
            color = colorScheme.onSurface,
        )
        when {
            node.cycle -> StatusTag(
                label = stringResource(R.string.kmod_dep_node_cycle),
                backgroundColor = colorScheme.errorContainer,
                contentColor = colorScheme.onErrorContainer,
            )

            node.loaded -> StatusTag(
                label = stringResource(R.string.kmod_dep_node_loaded),
                backgroundColor = colorScheme.secondaryContainer,
                contentColor = colorScheme.onSecondaryContainer,
            )

            node.managed -> StatusTag(
                label = stringResource(R.string.kmod_dep_node_unloaded),
                backgroundColor = colorScheme.surfaceContainerHigh,
                contentColor = colorScheme.onSurfaceContainerHigh,
            )

            node.system -> StatusTag(
                label = stringResource(R.string.kmod_dep_node_system),
                backgroundColor = colorScheme.tertiaryContainer,
                contentColor = colorScheme.onTertiaryContainer,
            )

            else -> StatusTag(
                label = stringResource(R.string.kmod_dep_node_missing),
                backgroundColor = colorScheme.surfaceContainerHigh,
                contentColor = colorScheme.onSurfaceContainerVariant,
            )
        }
    }
}

@Composable
private fun SelfCardMiuix(
    item: KmodSelfItem,
    busy: Boolean,
    onRemove: () -> Unit,
) {
    AppCard(modifier = Modifier.fillMaxWidth()) {
        BasicComponent(
            title = item.module.name,
            summary = kmodSelfSummary(item),
            startAction = { ModuleIconMiuix() },
            endActions = {
                StatusTag(
                    label = stringResource(R.string.kmod_status_loaded),
                    backgroundColor = colorScheme.secondaryContainer,
                    contentColor = colorScheme.onSecondaryContainer,
                )
                Spacer(Modifier.width(6.dp))
                IconButton(onClick = onRemove, enabled = !busy) {
                    Icon(
                        imageVector = Icons.Rounded.Delete,
                        contentDescription = stringResource(R.string.kmod_action_remove),
                        tint = colorScheme.error,
                    )
                }
            },
        )
    }
}

@Composable
private fun BlockedCardMiuix(
    names: List<String>,
    source: KmodBlockedSource,
    sukisuBlocked: Set<String>,
) {
    AppCard(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = stringResource(R.string.kmod_blocked_hint),
                style = textStyles.body2,
                color = colorScheme.onSurfaceVariantSummary,
            )
            kmodBlockedSourceText(source)?.let { label ->
                Text(
                    text = label,
                    style = textStyles.footnote1,
                    color = colorScheme.onSurfaceVariantSummary,
                )
            }
            HorizontalDivider(
                thickness = 0.5.dp,
                color = colorScheme.outline.copy(alpha = 0.5f),
            )
            names.forEach { name ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = name,
                        modifier = Modifier.weight(1f),
                        style = textStyles.body2,
                        fontFamily = FontFamily.Monospace,
                        color = colorScheme.onSurface,
                    )
                    if (name in sukisuBlocked) {
                        StatusTag(
                            label = stringResource(R.string.kmod_blocked_by_sukisu),
                            backgroundColor = colorScheme.primaryContainer,
                            contentColor = colorScheme.onPrimaryContainer,
                        )
                    }
                    StatusTag(
                        label = stringResource(R.string.kmod_status_blocked),
                        backgroundColor = colorScheme.errorContainer,
                        contentColor = colorScheme.onErrorContainer,
                    )
                }
            }
        }
    }
}

@Composable
private fun UnmanagedHeaderMiuix(
    count: Int,
    expanded: Boolean,
    onToggle: () -> Unit,
) {
    AppCard(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 4.dp),
    ) {
        BasicComponent(
            title = stringResource(R.string.kmod_section_unmanaged),
            summary = stringResource(R.string.kmod_unmanaged_count, count),
            endActions = {
                Icon(
                    imageVector = if (expanded) MiuixIcons.Symbol.ExpandLess.toImageVector() else MiuixIcons.Symbol.ExpandMore1.toImageVector(),
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                    tint = colorScheme.onSurfaceVariantActions,
                )
            },
            onClick = onToggle,
        )
    }
}

@Composable
private fun UnmanagedCardMiuix(
    item: KmodUnmanagedItem,
    graph: KmodDependencyGraph?,
    expanded: Boolean,
    busy: Boolean,
    onToggle: () -> Unit,
    actions: KernelModuleInstallerActions,
) {
    AppCard(modifier = Modifier.fillMaxWidth()) {
        BasicComponent(
            title = item.module.name,
            summary = stringResource(R.string.kmod_unmanaged_refcount, item.module.refCount),
            endActions = {
                Icon(
                    imageVector = if (expanded) MiuixIcons.Symbol.ExpandLess.toImageVector() else MiuixIcons.Symbol.ExpandMore1.toImageVector(),
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                    tint = colorScheme.onSurfaceVariantActions,
                )
            },
            onClick = onToggle,
        )
        AnimatedVisibility(
            visible = expanded,
            enter = expandVertically() + fadeIn(),
            exit = shrinkVertically() + fadeOut(),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 16.dp, end = 16.dp, bottom = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                HorizontalDivider(
                    thickness = 0.5.dp,
                    color = colorScheme.outline.copy(alpha = 0.5f),
                )
                val dependents = graph?.dependents(item.module.name).orEmpty()
                val chain = graph?.chainTree(item.module.name).orEmpty()
                if (dependents.isEmpty()) {
                    Text(
                        text = stringResource(R.string.kmod_dep_dependents_none),
                        style = textStyles.body2,
                        color = colorScheme.onSurfaceVariantSummary,
                    )
                } else {
                    Text(
                        text = stringResource(
                            R.string.kmod_dep_dependents,
                            dependents.joinToString(", "),
                        ),
                        style = textStyles.body2,
                        color = colorScheme.onSurface,
                    )
                }
                if (chain.size > 1) {
                    chain.drop(1).forEach { node -> KmodChainRowMiuix(node) }
                }
                TextButton(
                    text = stringResource(R.string.kmod_action_unload),
                    onClick = { actions.onRemove(item.module.name, false) },
                    enabled = !busy,
                    colors = ButtonDefaults.textButtonColors(
                        color = Color.Transparent,
                        textColor = colorScheme.error,
                    ),
                )
            }
        }
    }
}

@Composable
private fun MiuixEditorDialog(
    editor: KmodEditorState,
    snapshot: KmodSnapshot?,
    actions: KernelModuleInstallerActions,
) {
    val installing = editor.installing
    val methodItems = KmodLoadMethods.map { kmodMethodLabel(it) }
    val stageItems = KmodBootStages.map { kmodBootStageLabel(it) }

    OverlayDialog(
        show = true,
        title = stringResource(
            if (editor.editing) R.string.kmod_editor_title_edit else R.string.kmod_editor_title_install,
        ),
        summary = editor.fileName.ifBlank { editor.name },
        onDismissRequest = { if (!installing) actions.onDismissEditor() },
        insideMargin = DpSize(0.dp, 24.dp),
        content = {
            Column(
                modifier = Modifier
                    .heightIn(max = 620.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                AppCard(modifier = Modifier.fillMaxWidth()) {
                    if (!editor.editing) {
                        ArrowPreference(
                            title = stringResource(R.string.kmod_editor_pick_file),
                            summary = editor.fileName.ifBlank {
                                stringResource(R.string.kmod_editor_no_file)
                            },
                            enabled = !installing,
                            onClick = actions.onPickFile,
                        )
                        EditorProbeMiuix(editor = editor, snapshot = snapshot)
                    } else {
                        BasicComponent(
                            title = stringResource(R.string.kmod_editor_file_label),
                            summary = editor.fileName,
                        )
                    }
                }

                if (editor.archiveChoices.isNotEmpty()) {
                    AppCard(modifier = Modifier.fillMaxWidth()) {
                        BasicComponent(
                            title = stringResource(R.string.kmod_archive_choices_title),
                        )
                        if (editor.archiveChoices.none { it.matches }) {
                            Text(
                                text = stringResource(R.string.kmod_archive_none_matching),
                                modifier = Modifier.padding(
                                    start = 16.dp,
                                    end = 16.dp,
                                    bottom = 8.dp,
                                ),
                                style = textStyles.footnote1,
                                color = colorScheme.onSurfaceVariantSummary,
                            )
                        }
                        editor.archiveChoices.forEach { candidate ->
                            ArrowPreference(
                                title = candidate.fileName,
                                summary = candidate.kmi ?: "—",
                                enabled = !installing && !editor.probing,
                                onClick = { actions.onSelectArchiveEntry(candidate.path) },
                            )
                        }
                    }
                }

                AppCard(modifier = Modifier.fillMaxWidth()) {
                    BasicComponent(
                        title = stringResource(R.string.kmod_editor_name),
                        summary = editor.name.ifBlank { "—" },
                    )
                }

                AppCard(modifier = Modifier.fillMaxWidth()) {
                    OverlayDropdownPreference(
                        title = stringResource(R.string.kmod_editor_method),
                        items = methodItems,
                        selectedIndex = KmodLoadMethods.indexOf(editor.method).coerceAtLeast(0),
                        onSelectedIndexChange = { index ->
                            if (!installing) {
                                actions.onEditorChange(
                                    editor.copy(method = KmodLoadMethods[index]),
                                )
                            }
                        },
                    )
                }
                Text(
                    text = kmodMethodSummary(editor.method),
                    modifier = Modifier.padding(start = 16.dp),
                    style = textStyles.footnote1,
                    color = colorScheme.onSurfaceVariantSummary,
                )

                if (editor.method == KmodLoadMethod.CUSTOM) {
                    val commandFieldState = rememberControlledTextFieldState(editor.command) {
                        if (!installing) actions.onEditorChange(editor.copy(command = it))
                    }
                    AppCard(modifier = Modifier.fillMaxWidth()) {
                        TextField(
                            state = commandFieldState,
                            label = stringResource(R.string.kmod_editor_command),
                            modifier = Modifier.fillMaxWidth(),
                            enabled = !installing,
                            useLabelAsPlaceholder = editor.command.isEmpty(),
                            lineLimits = TextFieldLineLimits.MultiLine(maxHeightInLines = 3),
                        )
                    }
                    Text(
                        text = stringResource(R.string.kmod_editor_command_hint),
                        modifier = Modifier.padding(horizontal = 16.dp),
                        style = textStyles.footnote1,
                        color = colorScheme.onSurfaceVariantSummary,
                    )
                }

                val paramsFieldState = rememberControlledTextFieldState(editor.params) {
                    if (!installing) {
                        actions.onEditorChange(
                            editor.copy(params = it, paramsImported = false),
                        )
                    }
                }
                AppCard(modifier = Modifier.fillMaxWidth()) {
                    TextField(
                        state = paramsFieldState,
                        label = stringResource(R.string.kmod_editor_params),
                        modifier = Modifier.fillMaxWidth(),
                        enabled = !installing,
                        useLabelAsPlaceholder = editor.params.isEmpty(),
                        lineLimits = TextFieldLineLimits.MultiLine(maxHeightInLines = 2),
                    )
                }
                Text(
                    text = stringResource(R.string.kmod_editor_params_hint),
                    modifier = Modifier.padding(horizontal = 16.dp),
                    style = textStyles.footnote1,
                    color = colorScheme.onSurfaceVariantSummary,
                )
                if (editor.paramsImported) {
                    Text(
                        text = stringResource(R.string.kmod_editor_params_archive),
                        modifier = Modifier.padding(horizontal = 16.dp),
                        style = textStyles.footnote1,
                        color = colorScheme.primary,
                    )
                }

                AppCard(modifier = Modifier.fillMaxWidth()) {
                    OverlayDropdownPreference(
                        title = stringResource(R.string.kmod_editor_boot_stage),
                        items = stageItems,
                        selectedIndex = KmodBootStages.indexOf(editor.bootStage).coerceAtLeast(0),
                        onSelectedIndexChange = { index ->
                            if (!installing) {
                                actions.onEditorChange(
                                    editor.copy(bootStage = KmodBootStages[index]),
                                )
                            }
                        },
                    )
                }

                AppCard(modifier = Modifier.fillMaxWidth()) {
                    SwitchPreference(
                        title = stringResource(
                            if (editor.editing) {
                                R.string.kmod_editor_reload_after_save
                            } else {
                                R.string.kmod_editor_load_now
                            },
                        ),
                        checked = editor.loadNow,
                        enabled = !installing,
                        onCheckedChange = {
                            if (!installing) actions.onEditorChange(editor.copy(loadNow = it))
                        },
                    )
                }

                editor.error?.let { error ->
                    Text(
                        text = error,
                        modifier = Modifier.padding(horizontal = 16.dp),
                        style = textStyles.body2,
                        color = colorScheme.error,
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    TextButton(
                        text = stringResource(R.string.cancel),
                        onClick = actions.onDismissEditor,
                        enabled = !installing,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(
                        text = stringResource(
                            when {
                                installing && editor.editing -> R.string.kmod_editor_saving
                                installing -> R.string.kmod_editor_installing
                                editor.editing -> R.string.kmod_editor_confirm_save
                                else -> R.string.install
                            },
                        ),
                        onClick = actions.onSubmitEditor,
                        enabled = !installing &&
                            !editor.probing &&
                            (editor.editing || editor.probe?.isValid == true),
                        modifier = Modifier.weight(1f),
                        colors = ButtonDefaults.textButtonColorsPrimary(),
                    )
                }
            }
        },
    )
}

@Composable
private fun EditorProbeMiuix(
    editor: KmodEditorState,
    snapshot: KmodSnapshot?,
) {
    val probe = editor.probe
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        when {
            editor.probing -> Text(
                text = stringResource(R.string.kmod_editor_probing),
                style = textStyles.footnote1,
                color = colorScheme.onSurfaceVariantSummary,
            )

            probe == null -> Unit

            !probe.isValid -> Text(
                text = probe.failure?.let { kmodProbeFailureText(it) }
                    ?: stringResource(R.string.kmod_editor_invalid_file),
                style = textStyles.footnote1,
                color = colorScheme.error,
            )

            else -> {
                val depends = probe.info?.depends.orEmpty()
                if (depends.isNotEmpty()) {
                    Text(
                        text = stringResource(
                            R.string.kmod_editor_depends,
                            depends.joinToString(", "),
                        ),
                        style = textStyles.footnote2,
                        color = colorScheme.onSurfaceVariantSummary,
                    )
                }
                val declaredParams = probe.info?.params.orEmpty()
                if (declaredParams.isNotEmpty()) {
                    Text(
                        text = stringResource(
                            R.string.kmod_editor_params_declared,
                            declaredParams.joinToString(", ") { it.label },
                        ),
                        style = textStyles.footnote2,
                        color = colorScheme.onSurfaceVariantSummary,
                    )
                }
                kmodProbeKmiWarning(probe, snapshot?.kernelRelease.orEmpty())?.let { warning ->
                    Text(
                        text = warning,
                        style = textStyles.footnote2,
                        color = colorScheme.onSurfaceVariantSummary,
                    )
                }
                if (editor.duplicate) {
                    Text(
                        text = stringResource(R.string.kmod_editor_replace_warning, editor.name),
                        style = textStyles.footnote2,
                        color = colorScheme.error,
                    )
                }
            }
        }
    }
}

@Composable
private fun ErrorStateMiuix(
    modifier: Modifier = Modifier,
    onRetry: () -> Unit,
) {
    Column(
        modifier = modifier.padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterVertically),
    ) {
        Text(
            text = stringResource(R.string.kmod_load_failed),
            style = textStyles.title3,
            textAlign = TextAlign.Center,
        )
        TextButton(
            text = stringResource(R.string.kmod_retry),
            onClick = onRetry,
        )
    }
}

@Composable
private fun ModuleIconMiuix() {
    Box(
        modifier = Modifier
            .padding(end = 8.dp)
            .size(36.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(colorScheme.secondaryContainer),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = Icons.Rounded.Memory,
            contentDescription = null,
            modifier = Modifier.size(20.dp),
            tint = colorScheme.onSecondaryContainer,
        )
    }
}
