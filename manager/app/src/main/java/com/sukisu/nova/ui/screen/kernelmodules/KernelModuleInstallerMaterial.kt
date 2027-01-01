package com.sukisu.nova.ui.screen.kernelmodules

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SmallExtendedFloatingActionButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberTopAppBarState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.sukisu.nova.R
import com.sukisu.nova.ui.component.material.ExpressiveDialog
import com.sukisu.nova.ui.component.material.ExpressiveScaffold
import com.sukisu.nova.ui.component.material.IconTile
import com.sukisu.nova.ui.component.material.LargeFlexibleTopAppBar
import com.sukisu.nova.ui.component.material.SegmentedColumn
import com.sukisu.nova.ui.component.material.SegmentedDropdownItem
import com.sukisu.nova.ui.component.material.SegmentedItem
import com.sukisu.nova.ui.component.material.SegmentedListItem
import com.sukisu.nova.ui.component.material.SegmentedRadioItem
import com.sukisu.nova.ui.component.material.SegmentedSwitchItem
import com.sukisu.nova.ui.component.material.SegmentedTextField
import com.sukisu.nova.ui.component.material.TonalCard
import com.sukisu.nova.ui.component.material.TopBarBackButton
import com.sukisu.nova.ui.component.material.expressiveTopAppBarColors
import com.sukisu.nova.ui.component.statustag.StatusTag
import com.sukisu.nova.ui.util.CustomTextKey
import com.sukisu.nova.ui.util.customText
import com.sukisu.nova.ui.util.vermagicKmi

private val KmodLoadMethodsMaterial = listOf(
    KmodLoadMethod.KSUD,
    KmodLoadMethod.SYSTEM,
    KmodLoadMethod.CUSTOM,
)

private val KmodBootStagesMaterial = listOf(
    KmodBootStage.OFF,
    KmodBootStage.POST_FS_DATA,
    KmodBootStage.SERVICE,
)

@Composable
internal fun KernelModuleInstallerMaterial(
    state: KernelModuleInstallerUiState,
    actions: KernelModuleInstallerActions,
) {
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior(rememberTopAppBarState())
    val listState = rememberLazyListState()
    val fabThreshold = with(LocalDensity.current) { 100.dp.toPx() }
    val fabExpanded by remember {
        var lastIndex = 0
        var lastOffset = 0
        var scrollDelta = 0f
        var expanded = true
        derivedStateOf {
            val currentIndex = listState.firstVisibleItemIndex
            val currentOffset = listState.firstVisibleItemScrollOffset
            val delta = if (currentIndex == lastIndex) {
                (currentOffset - lastOffset).toFloat()
            } else if (currentIndex > lastIndex) {
                100f
            } else {
                -100f
            }
            scrollDelta = (scrollDelta + delta).coerceIn(-fabThreshold, fabThreshold)
            lastIndex = currentIndex
            lastOffset = currentOffset
            if (currentIndex == 0) {
                expanded = true
                scrollDelta = 0f
            } else if (expanded && scrollDelta >= fabThreshold) {
                expanded = false
                scrollDelta = 0f
            } else if (!expanded && scrollDelta <= -fabThreshold) {
                expanded = true
                scrollDelta = 0f
            }
            expanded
        }
    }

    ExpressiveScaffold(
        topBar = {
            LargeFlexibleTopAppBar(
                title = { Text(customText(CustomTextKey.PAGE_KERNEL_MODULES)) },
                navigationIcon = { TopBarBackButton(onClick = actions.onBack) },
                actions = {
                    IconButton(
                        onClick = actions.onRefresh,
                        enabled = !state.isLoading && !state.busy,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Refresh,
                            contentDescription = stringResource(R.string.refresh),
                        )
                    }
                },
                colors = expressiveTopAppBarColors(),
                windowInsets = WindowInsets.safeDrawing.only(
                    WindowInsetsSides.Top + WindowInsetsSides.Horizontal,
                ),
                scrollBehavior = scrollBehavior,
            )
        },
        floatingActionButton = {
            val installLabel = stringResource(R.string.install)
            SmallExtendedFloatingActionButton(
                expanded = fabExpanded,
                onClick = { if (!state.busy) actions.onInstall() },
                icon = { Icon(Icons.Rounded.Add, installLabel) },
                text = { Text(installLabel) },
            )
        },
        contentWindowInsets = WindowInsets.safeDrawing.only(
            WindowInsetsSides.Top + WindowInsetsSides.Horizontal,
        ),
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
                ErrorStateMaterial(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(padding),
                    onRetry = actions.onRefresh,
                )
            }

            else -> {
                LazyColumn(
                    state = listState,
                    modifier = Modifier
                        .fillMaxSize()
                        .nestedScroll(scrollBehavior.nestedScrollConnection)
                        .padding(horizontal = 16.dp),
                    contentPadding = padding,
                ) {
                    item(key = "overview") {
                        Box(Modifier.padding(top = 12.dp, bottom = 12.dp)) {
                            OverviewCardMaterial(snapshot)
                        }
                    }

                    item(key = "search") {
                        Box(Modifier.padding(bottom = 12.dp)) {
                            OutlinedTextField(
                                value = state.query,
                                onValueChange = actions.onSearchQueryChange,
                                modifier = Modifier.fillMaxWidth(),
                                singleLine = true,
                                shape = MaterialTheme.shapes.extraLarge,
                                label = { Text(stringResource(R.string.kmod_search)) },
                                leadingIcon = {
                                    Icon(Icons.Rounded.Search, contentDescription = null)
                                },
                                trailingIcon = {
                                    if (state.query.isNotEmpty()) {
                                        IconButton(onClick = actions.onClearSearch) {
                                            Icon(
                                                imageVector = Icons.Rounded.Close,
                                                contentDescription = stringResource(
                                                    R.string.kmod_search_clear,
                                                ),
                                            )
                                        }
                                    }
                                },
                            )
                        }
                    }

                    if (!snapshot.depAvailable) {
                        item(key = "dep-notice") {
                            Box(Modifier.padding(bottom = 12.dp)) {
                                NoticeCardMaterial(
                                    stringResource(R.string.kmod_dependency_unavailable),
                                )
                            }
                        }
                    }

                    if (!snapshot.manifestReadable) {
                        item(key = "manifest-notice") {
                            Box(Modifier.padding(bottom = 12.dp)) {
                                NoticeCardMaterial(
                                    stringResource(R.string.kmod_manifest_unreadable),
                                )
                            }
                        }
                    }

                    if (state.failed) {
                        item(key = "error-banner") {
                            Box(Modifier.padding(bottom = 12.dp)) {
                                TonalCard(
                                    modifier = Modifier.fillMaxWidth(),
                                    containerColor = MaterialTheme.colorScheme.errorContainer,
                                    contentColor = MaterialTheme.colorScheme.onErrorContainer,
                                    shape = MaterialTheme.shapes.large,
                                ) {
                                    Text(
                                        text = stringResource(R.string.kmod_load_failed),
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(16.dp),
                                        style = MaterialTheme.typography.bodyMedium,
                                    )
                                }
                            }
                        }
                    }

                    if (state.managed.isEmpty()) {
                        item(key = "empty") {
                            Box(Modifier.padding(bottom = 12.dp)) {
                                EmptyCardMaterial(onInstall = actions.onInstall)
                            }
                        }
                    } else {
                        item(key = "managed-title") {
                            SegmentedSectionTitle(
                                stringResource(R.string.kmod_section_managed),
                            )
                        }
                        itemsIndexed(
                            items = state.visibleManaged,
                            key = { _, item -> item.entry.name },
                        ) { index, managedItem ->
                            Box(
                                Modifier.padding(
                                    bottom = if (index == state.visibleManaged.lastIndex) {
                                        12.dp
                                    } else {
                                        2.dp
                                    },
                                ),
                            ) {
                                SegmentedItem(
                                    index = index,
                                    count = state.visibleManaged.size,
                                ) {
                                    ManagedItemMaterial(
                                        item = managedItem,
                                        snapshot = snapshot,
                                        graph = state.graph,
                                        expanded = managedItem.entry.name in state.expanded,
                                        busy = state.busy,
                                        onToggle = {
                                            actions.onToggleExpanded(managedItem.entry.name)
                                        },
                                        actions = actions,
                                    )
                                }
                            }
                        }
                        if (state.visibleManaged.isEmpty()) {
                            item(key = "managed-search-empty") {
                                Box(Modifier.padding(bottom = 12.dp)) {
                                    SegmentedListItem(
                                        headlineContent = {
                                            Text(
                                                text = stringResource(
                                                    R.string.kmod_search_empty,
                                                    state.query,
                                                ),
                                            )
                                        },
                                    )
                                }
                            }
                        }
                    }

                    if (state.selfModules.isNotEmpty()) {
                        item(key = "self-title") {
                            SegmentedSectionTitle(stringResource(R.string.kmod_section_self))
                        }
                        itemsIndexed(
                            items = state.selfModules,
                            key = { _, item -> "self-${item.module.name}" },
                        ) { index, selfItem ->
                            Box(
                                Modifier.padding(
                                    bottom = if (index == state.selfModules.lastIndex) {
                                        12.dp
                                    } else {
                                        2.dp
                                    },
                                ),
                            ) {
                                SegmentedItem(index = index, count = state.selfModules.size) {
                                    SelfItemMaterial(
                                        item = selfItem,
                                        busy = state.busy,
                                        onRemove = { actions.onRemoveSelf(selfItem.module.name) },
                                    )
                                }
                            }
                        }
                    }

                    if (state.visibleBlocked.isNotEmpty()) {
                        item(key = "blocked-title") {
                            SegmentedSectionTitle(stringResource(R.string.kmod_section_blocked))
                        }
                        item(key = "blocked-hint") {
                            Column(
                                modifier = Modifier.padding(start = 16.dp, bottom = 8.dp),
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                Text(
                                    text = stringResource(R.string.kmod_blocked_hint),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                kmodBlockedSourceText(state.blockedSource)?.let { label ->
                                    Text(
                                        text = label,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                        itemsIndexed(
                            items = state.visibleBlocked,
                            key = { _, name -> "blocked-$name" },
                        ) { index, name ->
                            Box(
                                Modifier.padding(
                                    bottom = if (index == state.visibleBlocked.lastIndex) {
                                        12.dp
                                    } else {
                                        2.dp
                                    },
                                ),
                            ) {
                                SegmentedItem(index = index, count = state.visibleBlocked.size) {
                                    SegmentedListItem(
                                        headlineContent = {
                                            Text(
                                                text = name,
                                                style = MaterialTheme.typography.bodyMedium,
                                                fontFamily = FontFamily.Monospace,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        },
                                        trailingContent = {
                                            Row(
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement =
                                                Arrangement.spacedBy(4.dp),
                                            ) {
                                                if (name in state.sukisuBlocked) {
                                                    StatusTag(
                                                        label = stringResource(
                                                            R.string.kmod_blocked_by_sukisu,
                                                        ),
                                                        backgroundColor = MaterialTheme
                                                            .colorScheme.primaryContainer,
                                                        contentColor = MaterialTheme
                                                            .colorScheme.onPrimaryContainer,
                                                    )
                                                }
                                                StatusTag(
                                                    label = stringResource(
                                                        R.string.kmod_status_blocked,
                                                    ),
                                                    backgroundColor = MaterialTheme
                                                        .colorScheme.errorContainer,
                                                    contentColor = MaterialTheme
                                                        .colorScheme.onErrorContainer,
                                                )
                                            }
                                        },
                                    )
                                }
                            }
                        }
                    }

                    if (state.unmanaged.isNotEmpty()) {
                        item(key = "unmanaged-title") {
                            SegmentedSectionTitle(stringResource(R.string.kmod_section_unmanaged))
                        }
                        item(key = "unmanaged-header") {
                            Box(
                                Modifier.padding(
                                    bottom = if (state.unmanagedExpanded) 2.dp else 12.dp,
                                ),
                            ) {
                                SegmentedItem(index = 0, count = 1) {
                                    SegmentedListItem(
                                        headlineContent = {
                                            Text(
                                                text = stringResource(
                                                    R.string.kmod_unmanaged_count,
                                                    state.unmanaged.size,
                                                ),
                                                style = MaterialTheme.typography.titleMedium,
                                                fontWeight = FontWeight.SemiBold,
                                            )
                                        },
                                        supportingContent = {
                                            Text(
                                                text = if (state.unmanagedExpanded) {
                                                    stringResource(R.string.kmod_collapse)
                                                } else {
                                                    stringResource(R.string.kmod_expand)
                                                },
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                        },
                                        trailingContent = {
                                            Icon(
                                                imageVector = if (state.unmanagedExpanded) {
                                                    Icons.Rounded.ExpandLess
                                                } else {
                                                    Icons.Rounded.ExpandMore
                                                },
                                                contentDescription = null,
                                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                        },
                                        onClick = actions.onToggleUnmanagedSection,
                                    )
                                }
                            }
                        }
                        if (state.unmanagedExpanded) {
                            if (state.hiddenSystemUnmanaged > 0) {
                                item(key = "unmanaged-system-toggle") {
                                    Box(Modifier.padding(bottom = 2.dp)) {
                                        SegmentedItem(index = 0, count = 1) {
                                            SegmentedSwitchItem(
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
                            }
                            if (state.visibleUnmanaged.isEmpty()) {
                                item(key = "unmanaged-empty") {
                                    Box(Modifier.padding(bottom = 12.dp)) {
                                        SegmentedItem(index = 0, count = 1) {
                                            SegmentedListItem(
                                                headlineContent = {
                                                    Text(
                                                        text = if (state.query.isNotBlank()) {
                                                            stringResource(
                                                                R.string.kmod_search_empty,
                                                                state.query,
                                                            )
                                                        } else {
                                                            stringResource(
                                                                R.string.kmod_unmanaged_only_system,
                                                            )
                                                        },
                                                    )
                                                },
                                            )
                                        }
                                    }
                                }
                            }
                            itemsIndexed(
                                items = state.visibleUnmanaged,
                                key = { _, item -> "unmanaged-${item.module.name}" },
                            ) { index, unmanagedItem ->
                                Box(
                                    Modifier.padding(
                                        bottom = if (index == state.visibleUnmanaged.lastIndex) {
                                            12.dp
                                        } else {
                                            2.dp
                                        },
                                    ),
                                ) {
                                    SegmentedItem(
                                        index = index,
                                        count = state.visibleUnmanaged.size,
                                    ) {
                                        UnmanagedItemMaterial(
                                            item = unmanagedItem,
                                            graph = state.graph,
                                            expanded = unmanagedItem.module.name in
                                                state.expandedUnmanaged,
                                            busy = state.busy,
                                            onToggle = {
                                                actions.onToggleUnmanagedItem(
                                                    unmanagedItem.module.name,
                                                )
                                            },
                                            actions = actions,
                                        )
                                    }
                                }
                            }
                        }
                    }

                    item(key = "bottom-inset") {
                        Spacer(
                            Modifier.height(
                                WindowInsets.navigationBars
                                    .asPaddingValues()
                                    .calculateBottomPadding(),
                            ),
                        )
                    }
                }
            }
        }
    }

    state.editor?.let { editor ->
        MaterialEditorDialog(
            editor = editor,
            snapshot = state.snapshot,
            actions = actions,
        )
    }
}

@Composable
private fun SegmentedSectionTitle(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleSmallEmphasized,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 16.dp, bottom = 8.dp),
    )
}

@Composable
private fun SelfItemMaterial(
    item: KmodSelfItem,
    busy: Boolean,
    onRemove: () -> Unit,
) {
    SegmentedListItem(
        leadingContent = {
            IconTile(icon = Icons.Rounded.Memory, contentDescription = null)
        },
        headlineContent = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = item.module.name,
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                StatusTag(
                    label = stringResource(R.string.kmod_status_loaded),
                    backgroundColor = MaterialTheme.colorScheme.secondaryContainer,
                    contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                )
            }
        },
        supportingContent = {
            Text(
                text = kmodSelfSummary(item),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        },
        trailingContent = {
            IconButton(onClick = onRemove, enabled = !busy) {
                Icon(
                    imageVector = Icons.Rounded.Delete,
                    contentDescription = stringResource(R.string.kmod_action_remove),
                    tint = MaterialTheme.colorScheme.error,
                )
            }
        },
    )
}

@Composable
private fun OverviewCardMaterial(snapshot: KmodSnapshot) {
    val loadedCount = snapshot.manifest.modules.count { it.name in snapshot.loaded }
    TonalCard(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 12.dp),
        containerColor = MaterialTheme.colorScheme.primaryContainer,
        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
        shape = MaterialTheme.shapes.extraLarge,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(20.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(52.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.12f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.Memory,
                    contentDescription = null,
                    modifier = Modifier.size(26.dp),
                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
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
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.SemiBold,
                )
                if (snapshot.kernelRelease.isNotBlank()) {
                    Text(
                        text = stringResource(R.string.kmod_overview_kernel, snapshot.kernelRelease),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    vermagicKmi(snapshot.kernelRelease)?.let { kmi ->
                        Text(
                            text = stringResource(R.string.kmod_overview_kmi, kmi),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                }
                val ksud = snapshot.ksudPath
                Text(
                    text = if (ksud != null) {
                        stringResource(R.string.kmod_overview_ksud, ksud)
                    } else {
                        stringResource(R.string.kmod_overview_ksud_missing)
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    fontFamily = if (ksud != null) FontFamily.Monospace else FontFamily.Default,
                    color = if (ksud != null) {
                        MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.8f)
                    } else {
                        MaterialTheme.colorScheme.error
                    },
                )
                Text(
                    text = stringResource(R.string.kmod_overview_storage, KMOD_DIR),
                    style = MaterialTheme.typography.bodyMedium,
                    fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.8f),
                )
            }
        }
    }
}

@Composable
private fun NoticeCardMaterial(message: String) {
    TonalCard(
        modifier = Modifier.fillMaxWidth(),
        containerColor = MaterialTheme.colorScheme.tertiaryContainer,
        contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
        shape = MaterialTheme.shapes.large,
    ) {
        Text(
            text = message,
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            style = MaterialTheme.typography.bodyMedium,
        )
    }
}

@Composable
private fun EmptyCardMaterial(onInstall: () -> Unit) {
    TonalCard(
        modifier = Modifier.fillMaxWidth(),
        containerColor = MaterialTheme.colorScheme.surfaceBright,
        shape = MaterialTheme.shapes.large,
    ) {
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
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = stringResource(R.string.kmod_empty_title),
                style = MaterialTheme.typography.titleMedium,
            )
            Text(
                text = stringResource(R.string.kmod_empty_summary),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
            FilledTonalButton(onClick = onInstall) {
                Text(stringResource(R.string.kmod_install_first))
            }
        }
    }
}

@Composable
private fun ManagedItemMaterial(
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
    val background = when {
        !item.filePresent -> MaterialTheme.colorScheme.errorContainer
        loaded -> MaterialTheme.colorScheme.secondaryContainer
        else -> MaterialTheme.colorScheme.surfaceVariant
    }
    val content = when {
        !item.filePresent -> MaterialTheme.colorScheme.onErrorContainer
        loaded -> MaterialTheme.colorScheme.onSecondaryContainer
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }

    SegmentedListItem(
        onClick = onToggle,
        leadingContent = {
            IconTile(icon = Icons.Rounded.Memory, contentDescription = null)
        },
        headlineContent = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = item.entry.name,
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                StatusTag(
                    label = statusLabel,
                    backgroundColor = background,
                    contentColor = content,
                )
            }
        },
        supportingContent = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = kmodManagedSummary(item),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                AnimatedVisibility(
                    visible = expanded,
                    enter = expandVertically() + fadeIn(),
                    exit = shrinkVertically() + fadeOut(),
                ) {
                    ManagedDetailsMaterial(
                        item = item,
                        snapshot = snapshot,
                        graph = graph,
                        busy = busy,
                        actions = actions,
                    )
                }
            }
        },
        trailingContent = {
            Icon(
                imageVector = if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        },
    )
}

@Composable
private fun ManagedDetailsMaterial(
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
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        Text(
            text = stringResource(R.string.kmod_dep_title),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (declared.isEmpty() && soft.isEmpty()) {
            Text(
                text = stringResource(R.string.kmod_dep_none),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            if (declared.isNotEmpty()) {
                Text(
                    text = stringResource(
                        R.string.kmod_dep_declared,
                        declared.joinToString(", "),
                    ),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            if (soft.isNotEmpty()) {
                Text(
                    text = stringResource(R.string.kmod_dep_soft, soft.joinToString(", ")),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            if (chain.size > 1) {
                chain.forEach { node -> KmodChainRowMaterial(node) }
            }
            if (loadOrder.size > 1) {
                Text(
                    text = stringResource(
                        R.string.kmod_dep_load_order,
                        loadOrder.joinToString(" → "),
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }
        if (dependents.isEmpty()) {
            Text(
                text = stringResource(R.string.kmod_dep_dependents_none),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            Text(
                text = stringResource(
                    R.string.kmod_dep_dependents,
                    dependents.joinToString(", "),
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            dependents.forEach { dependent ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = dependent,
                        modifier = Modifier.weight(1f),
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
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
                            MaterialTheme.colorScheme.secondaryContainer
                        } else {
                            MaterialTheme.colorScheme.surfaceVariant
                        },
                        contentColor = if (dependent in snapshot.loaded) {
                            MaterialTheme.colorScheme.onSecondaryContainer
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                    )
                }
            }
        }
        item.bootLog?.let { log ->
            Text(
                text = stringResource(R.string.kmod_boot_log_title),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = log,
                style = MaterialTheme.typography.bodySmall,
                fontFamily = FontFamily.Monospace,
                fontSize = 11.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (item.filePresent) {
                FilledTonalButton(
                    onClick = {
                        if (item.loaded) {
                            actions.onUnload(entry.name)
                        } else {
                            actions.onLoad(entry.name)
                        }
                    },
                    enabled = !busy,
                    colors = if (item.loaded) {
                        ButtonDefaults.filledTonalButtonColors()
                    } else {
                        ButtonDefaults.filledTonalButtonColors(
                            containerColor = MaterialTheme.colorScheme.primaryContainer,
                            contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                        )
                    },
                ) {
                    Text(
                        stringResource(
                            if (item.loaded) {
                                R.string.kmod_action_unload
                            } else {
                                R.string.kmod_action_load
                            },
                        ),
                    )
                }
            }
            FilledTonalButton(
                onClick = { actions.onEdit(entry) },
                enabled = !busy,
            ) {
                Text(stringResource(R.string.kmod_action_edit))
            }
            FilledTonalButton(
                onClick = { actions.onRemove(entry.name, true) },
                enabled = !busy,
                colors = ButtonDefaults.filledTonalButtonColors(
                    containerColor = MaterialTheme.colorScheme.errorContainer,
                    contentColor = MaterialTheme.colorScheme.onErrorContainer,
                ),
            ) {
                Text(stringResource(R.string.kmod_action_remove))
            }
        }
    }
}

@Composable
private fun KmodChainRowMaterial(node: KmodChainNode) {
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
            style = MaterialTheme.typography.bodySmall,
            fontFamily = FontFamily.Monospace,
        )
        when {
            node.cycle -> StatusTag(
                label = stringResource(R.string.kmod_dep_node_cycle),
                backgroundColor = MaterialTheme.colorScheme.errorContainer,
                contentColor = MaterialTheme.colorScheme.onErrorContainer,
            )

            node.loaded -> StatusTag(
                label = stringResource(R.string.kmod_dep_node_loaded),
                backgroundColor = MaterialTheme.colorScheme.secondaryContainer,
                contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
            )

            node.managed -> StatusTag(
                label = stringResource(R.string.kmod_dep_node_unloaded),
                backgroundColor = MaterialTheme.colorScheme.surfaceVariant,
                contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            node.system -> StatusTag(
                label = stringResource(R.string.kmod_dep_node_system),
                backgroundColor = MaterialTheme.colorScheme.tertiaryContainer,
                contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
            )

            else -> StatusTag(
                label = stringResource(R.string.kmod_dep_node_missing),
                backgroundColor = MaterialTheme.colorScheme.surfaceVariant,
                contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun UnmanagedItemMaterial(
    item: KmodUnmanagedItem,
    graph: KmodDependencyGraph?,
    expanded: Boolean,
    busy: Boolean,
    onToggle: () -> Unit,
    actions: KernelModuleInstallerActions,
) {
    SegmentedListItem(
        onClick = onToggle,
        headlineContent = {
            Text(
                text = item.module.name,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        },
        supportingContent = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = stringResource(
                        R.string.kmod_unmanaged_refcount,
                        item.module.refCount,
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                AnimatedVisibility(
                    visible = expanded,
                    enter = expandVertically() + fadeIn(),
                    exit = shrinkVertically() + fadeOut(),
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        if (item.dependents.isEmpty()) {
                            Text(
                                text = stringResource(R.string.kmod_dep_dependents_none),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        } else {
                            Text(
                                text = stringResource(
                                    R.string.kmod_dep_dependents,
                                    item.dependents.joinToString(", "),
                                ),
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                        graph?.chainTree(item.module.name)
                            ?.drop(1)
                            ?.takeIf { it.isNotEmpty() }
                            ?.forEach { node -> KmodChainRowMaterial(node) }
                        if (item.module.usedBy.isNotEmpty()) {
                            Text(
                                text = stringResource(
                                    R.string.kmod_unmanaged_used_by,
                                    item.module.usedBy.joinToString(", "),
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        FilledTonalButton(
                            onClick = { actions.onRemove(item.module.name, false) },
                            enabled = !busy,
                            colors = ButtonDefaults.filledTonalButtonColors(
                                containerColor = MaterialTheme.colorScheme.errorContainer,
                                contentColor = MaterialTheme.colorScheme.onErrorContainer,
                            ),
                        ) {
                            Text(stringResource(R.string.kmod_action_unload))
                        }
                    }
                }
            }
        },
        trailingContent = {
            Icon(
                imageVector = if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        },
    )
}

@Composable
private fun MaterialEditorDialog(
    editor: KmodEditorState,
    snapshot: KmodSnapshot?,
    actions: KernelModuleInstallerActions,
) {
    val installing = editor.installing
    ExpressiveDialog(
        onDismissRequest = { if (!installing) actions.onDismissEditor() },
        title = {
            Text(
                stringResource(
                    if (editor.editing) {
                        R.string.kmod_editor_title_edit
                    } else {
                        R.string.kmod_editor_title_install
                    },
                ),
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .heightIn(max = 520.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                SegmentedColumn {
                    item(key = "file") {
                        if (!editor.editing) {
                            SegmentedListItem(
                                onClick = if (installing) null else actions.onPickFile,
                                leadingContent = {
                                    IconTile(Icons.Rounded.Memory, contentDescription = null)
                                },
                                headlineContent = {
                                    Text(stringResource(R.string.kmod_editor_pick_file))
                                },
                                supportingContent = {
                                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                        Text(
                                            text = editor.fileName.ifBlank {
                                                stringResource(R.string.kmod_editor_no_file)
                                            },
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                        EditorProbeMaterial(editor, snapshot)
                                    }
                                },
                            )
                        } else {
                            SegmentedListItem(
                                overlineContent = {
                                    Text(stringResource(R.string.kmod_editor_file_label))
                                },
                                headlineContent = {
                                    Text(
                                        text = editor.fileName,
                                        style = MaterialTheme.typography.bodyMedium,
                                    )
                                },
                            )
                        }
                    }
                    item(key = "name") {
                        SegmentedListItem(
                            overlineContent = {
                                Text(stringResource(R.string.kmod_editor_name))
                            },
                            headlineContent = {
                                Text(
                                    text = editor.name.ifBlank { "—" },
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontFamily = FontFamily.Monospace,
                                )
                            },
                        )
                    }
                }

                if (editor.archiveChoices.isNotEmpty()) {
                    SegmentedColumn(title = stringResource(R.string.kmod_archive_choices_title)) {
                        if (editor.archiveChoices.none { it.matches }) {
                            item(key = "archive-hint") {
                                SegmentedListItem(
                                    headlineContent = {
                                        Text(
                                            text = stringResource(
                                                R.string.kmod_archive_none_matching,
                                            ),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    },
                                )
                            }
                        }
                        editor.archiveChoices.forEach { candidate ->
                            item(key = "archive-${candidate.path}") {
                                val onEntryClick: (() -> Unit)? =
                                    if (installing || editor.probing) {
                                        null
                                    } else {
                                        { actions.onSelectArchiveEntry(candidate.path) }
                                    }
                                SegmentedListItem(
                                    headlineContent = {
                                        Text(
                                            text = candidate.fileName,
                                            style = MaterialTheme.typography.bodyMedium,
                                            fontFamily = FontFamily.Monospace,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    },
                                    supportingContent = {
                                        Text(
                                            text = candidate.kmi ?: "—",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    },
                                    onClick = onEntryClick,
                                )
                            }
                        }
                    }
                }

                SegmentedColumn(title = stringResource(R.string.kmod_editor_method)) {
                    KmodLoadMethodsMaterial.forEach { method ->
                        item(key = "method-${method.id}") {
                            SegmentedRadioItem(
                                title = kmodMethodLabel(method),
                                summary = kmodMethodSummary(method),
                                selected = editor.method == method,
                                enabled = !installing,
                                onClick = {
                                    actions.onEditorChange(editor.copy(method = method))
                                },
                            )
                        }
                    }
                }

                SegmentedColumn {
                    if (editor.method == KmodLoadMethod.CUSTOM) {
                        item(key = "command") {
                            SegmentedTextField(
                                label = stringResource(R.string.kmod_editor_command),
                                value = editor.command,
                                onValueChange = {
                                    actions.onEditorChange(editor.copy(command = it))
                                },
                                enabled = !installing,
                                placeholder = null,
                                lineLimits = TextFieldLineLimits.MultiLine(maxHeightInLines = 3),
                                supportingContent = {
                                    Text(
                                        text = stringResource(R.string.kmod_editor_command_hint),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                },
                            )
                        }
                    }
                    item(key = "params") {
                        SegmentedTextField(
                            label = stringResource(R.string.kmod_editor_params),
                            value = editor.params,
                            onValueChange = {
                                actions.onEditorChange(
                                    editor.copy(params = it, paramsImported = false),
                                )
                            },
                            enabled = !installing,
                            placeholder = null,
                            lineLimits = TextFieldLineLimits.MultiLine(maxHeightInLines = 2),
                            supportingContent = {
                                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Text(
                                        text = stringResource(R.string.kmod_editor_params_hint),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    if (editor.paramsImported) {
                                        Text(
                                            text = stringResource(
                                                R.string.kmod_editor_params_archive,
                                            ),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.primary,
                                        )
                                    }
                                }
                            },
                        )
                    }
                    item(key = "boot") {
                        SegmentedDropdownItem(
                            title = stringResource(R.string.kmod_editor_boot_stage),
                            enabled = !installing,
                            items = KmodBootStagesMaterial.map { kmodBootStageLabel(it) },
                            selectedIndex = KmodBootStagesMaterial
                                .indexOf(editor.bootStage)
                                .coerceAtLeast(0),
                            onItemSelected = { index ->
                                actions.onEditorChange(
                                    editor.copy(bootStage = KmodBootStagesMaterial[index]),
                                )
                            },
                        )
                    }
                    item(key = "load-now") {
                        SegmentedSwitchItem(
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
                                actions.onEditorChange(editor.copy(loadNow = it))
                            },
                        )
                    }
                }

                editor.error?.let { error ->
                    Text(
                        text = error,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = actions.onSubmitEditor,
                enabled = !installing &&
                    !editor.probing &&
                    (editor.editing || editor.probe?.isValid == true),
            ) {
                Text(
                    stringResource(
                        when {
                            installing && editor.editing -> R.string.kmod_editor_saving
                            installing -> R.string.kmod_editor_installing
                            editor.editing -> R.string.kmod_editor_confirm_save
                            else -> R.string.install
                        },
                    ),
                )
            }
        },
        dismissButton = {
            TextButton(
                onClick = actions.onDismissEditor,
                enabled = !installing,
            ) {
                Text(stringResource(R.string.cancel))
            }
        },
    )
}

@Composable
private fun EditorProbeMaterial(
    editor: KmodEditorState,
    snapshot: KmodSnapshot?,
) {
    val probe = editor.probe
    when {
        editor.probing -> Text(
            text = stringResource(R.string.kmod_editor_probing),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        probe == null -> Unit

        !probe.isValid -> Text(
            text = probe.failure?.let { kmodProbeFailureText(it) }
                ?: stringResource(R.string.kmod_editor_invalid_file),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error,
        )

        else -> Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            val depends = probe.info?.depends.orEmpty()
            if (depends.isNotEmpty()) {
                Text(
                    text = stringResource(
                        R.string.kmod_editor_depends,
                        depends.joinToString(", "),
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            val declaredParams = probe.info?.params.orEmpty()
            if (declaredParams.isNotEmpty()) {
                Text(
                    text = stringResource(
                        R.string.kmod_editor_params_declared,
                        declaredParams.joinToString(", ") { it.label },
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            kmodProbeKmiWarning(probe, snapshot?.kernelRelease.orEmpty())?.let { warning ->
                Text(
                    text = warning,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (editor.duplicate) {
                Text(
                    text = stringResource(R.string.kmod_editor_replace_warning, editor.name),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }
    }
}

@Composable
private fun ErrorStateMaterial(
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
            style = MaterialTheme.typography.titleMedium,
            textAlign = TextAlign.Center,
        )
        TextButton(onClick = onRetry) {
            Text(stringResource(R.string.kmod_retry))
        }
    }
}
