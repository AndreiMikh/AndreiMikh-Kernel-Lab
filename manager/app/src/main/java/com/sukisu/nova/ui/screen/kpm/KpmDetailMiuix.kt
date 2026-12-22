package com.sukisu.nova.ui.screen.kpm

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.sukisu.nova.R
import com.sukisu.nova.ui.component.rememberControlledTextFieldState
import com.sukisu.nova.ui.component.miuix.AppCard
import com.sukisu.nova.ui.component.miuix.AppScaffold
import com.sukisu.nova.ui.component.miuix.TopAppBar
import com.sukisu.nova.ui.navigation3.Navigator
import com.sukisu.nova.ui.viewmodel.KpmDetailViewModel
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.CircularProgressIndicator
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.Switch
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.symbol.toImageVector
import top.yukonga.miuix.kmp.icon.symbol.Back
import top.yukonga.miuix.kmp.preference.OverlayDropdownPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme.colorScheme

private val detailStages = listOf("post-fs-data", "service", "late-load")
private const val CONFIG_LIMIT = 64 * 1024

@Composable
fun KpmDetailMiuix(navigator: Navigator, viewModel: KpmDetailViewModel, state: KpmDetailUiState) {
    val context = LocalContext.current
    AppScaffold(
        topBar = {
            TopAppBar(
                title = stringResource(R.string.kpm_detail_title),
                navigationIcon = {
                    IconButton(onClick = { navigator.pop() }) {
                        Icon(MiuixIcons.Symbol.Back.toImageVector(), null, tint = colorScheme.onBackground)
                    }
                },
            )
        },
    ) { padding ->
        if (state.isLoading && state.module == null) {
            Column(
                modifier = Modifier.fillMaxSize().padding(padding),
                verticalArrangement = Arrangement.Center,
            ) {
                CircularProgressIndicator(Modifier.padding(24.dp).size(32.dp))
            }
            return@AppScaffold
        }

        val module = state.module
        val installed = module?.installed != false
        var argsDraft by remember(module?.args) { mutableStateOf(module?.args.orEmpty()) }

        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item(key = "header") {
                AppCard(Modifier.fillMaxWidth(), insideMargin = PaddingValues(20.dp)) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(module?.name ?: state.moduleId, fontSize = 20.sp)
                        val metadata = listOfNotNull(
                            module?.version?.takeIf { it.isNotBlank() },
                            module?.author?.takeIf { it.isNotBlank() },
                        ).joinToString(" · ")
                        if (metadata.isNotBlank()) {
                            Text(metadata, fontSize = 13.sp, color = colorScheme.onSurfaceVariantSummary)
                        }
                        Text(
                            stringResource(
                                if (module?.loaded == true) R.string.kpm_detail_loaded
                                else R.string.kpm_detail_not_loaded
                            ),
                            fontSize = 12.sp,
                            color = colorScheme.primary,
                        )
                        if (!installed) {
                            Text(
                                stringResource(R.string.kpm_detail_transient),
                                fontSize = 12.sp,
                                color = colorScheme.error,
                            )
                        }
                        module?.description?.takeIf { it.isNotBlank() }?.let {
                            Text(it, fontSize = 14.sp, color = colorScheme.onSurfaceVariantSummary)
                        }
                    }
                }
            }

            if (installed) item(key = "autostart") {
                AppCard(Modifier.fillMaxWidth(), insideMargin = PaddingValues(16.dp)) {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Row(
                            Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(stringResource(R.string.kpm_detail_autostart), fontSize = 16.sp)
                                Text(
                                    stringResource(R.string.kpm_detail_autostart_summary),
                                    fontSize = 12.sp,
                                    color = colorScheme.onSurfaceVariantSummary,
                                )
                            }
                            Switch(
                                checked = module?.enabled == true,
                                onCheckedChange = viewModel::setEnabled,
                                enabled = module != null && !state.isBusy,
                            )
                        }
                        OverlayDropdownPreference(
                            title = stringResource(R.string.kpm_detail_stage),
                            items = detailStages,
                            selectedIndex = detailStages.indexOf(module?.bootStage).coerceAtLeast(0),
                            enabled = module != null && !state.isBusy,
                        ) { index ->
                            viewModel.setStage(detailStages[index])
                        }
                    }
                }
            }

            if (installed) item(key = "args") {
                AppCard(Modifier.fillMaxWidth(), insideMargin = PaddingValues(16.dp)) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        val argsFieldState = rememberControlledTextFieldState(argsDraft) { argsDraft = it }
                        TextField(
                            state = argsFieldState,
                            label = stringResource(R.string.kpm_detail_args),
                            lineLimits = TextFieldLineLimits.SingleLine,
                            enabled = module != null && !state.isBusy,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        TextButton(
                            text = stringResource(R.string.kpm_detail_save_args),
                            onClick = { viewModel.setArgs(argsDraft) },
                            enabled = module != null && !state.isBusy && argsDraft != module.args,
                            colors = ButtonDefaults.textButtonColorsPrimary(),
                        )
                    }
                }
            }

            if (installed) item(key = "config") {
                AppCard(Modifier.fillMaxWidth(), insideMargin = PaddingValues(16.dp)) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(stringResource(R.string.kpm_detail_config), fontSize = 18.sp)
                        if (!state.configSupported) {
                            Text(
                                stringResource(R.string.kpm_detail_config_unsupported),
                                fontSize = 12.sp,
                                color = colorScheme.error,
                            )
                        }
                        val configFieldState = rememberControlledTextFieldState(
                            state.configText,
                            viewModel::updateConfig,
                        )
                        TextField(
                            state = configFieldState,
                            label = stringResource(R.string.kpm_detail_config_hint),
                            lineLimits = TextFieldLineLimits.MultiLine(),
                            enabled = module != null && !state.isBusy,
                            modifier = Modifier.fillMaxWidth().height(240.dp),
                        )
                        Text(
                            "${state.configSize} / $CONFIG_LIMIT",
                            fontSize = 12.sp,
                            color = if (state.configSize > CONFIG_LIMIT) colorScheme.error
                            else colorScheme.onSurfaceVariantSummary,
                        )
                        FlowRow(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            TextButton(
                                text = stringResource(R.string.kpm_detail_save),
                                onClick = { viewModel.saveConfig(context, false) },
                                enabled = !state.isBusy && state.configDirty,
                                colors = ButtonDefaults.textButtonColorsPrimary(),
                            )
                            TextButton(
                                text = stringResource(R.string.kpm_detail_save_apply),
                                onClick = { viewModel.saveConfig(context, true) },
                                enabled = !state.isBusy && module != null,
                                colors = ButtonDefaults.textButtonColorsPrimary(),
                            )
                            TextButton(
                                text = stringResource(R.string.kpm_detail_capture),
                                onClick = viewModel::capture,
                                enabled = !state.isBusy && module?.loaded == true,
                            )
                            TextButton(
                                text = stringResource(R.string.kpm_detail_clear),
                                onClick = viewModel::clearConfig,
                                enabled = !state.isBusy && state.configExists,
                            )
                        }
                    }
                }
            }

            item(key = "actions") {
                FlowRow(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    TextButton(
                        text = stringResource(R.string.kpm_detail_reload),
                        onClick = viewModel::reload,
                        enabled = !state.isBusy && module != null && installed,
                        colors = ButtonDefaults.textButtonColorsPrimary(),
                    )
                    TextButton(
                        text = stringResource(R.string.kpm_uninstall),
                        onClick = { if (installed) viewModel.uninstall() else viewModel.unload() },
                        enabled = !state.isBusy && module != null,
                    )
                }
            }

            state.error?.let { error ->
                item(key = "error") { Text(error, color = colorScheme.error) }
            }
            state.message?.let { message ->
                item(key = "message") { Text(message, color = colorScheme.primary) }
            }
        }
    }
}
