package com.sukisu.nova.ui.screen.kpm

import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.sukisu.nova.R
import com.sukisu.nova.ui.component.material.SegmentedDropdownItem
import com.sukisu.nova.ui.component.material.SegmentedSwitchItem
import com.sukisu.nova.ui.component.material.SegmentedTextField
import com.sukisu.nova.ui.navigation3.Navigator
import com.sukisu.nova.ui.viewmodel.KpmDetailViewModel

private val kpmStages = listOf("post-fs-data", "service", "late-load")
private const val KPM_CONFIG_LIMIT = 64 * 1024

@Composable
fun KpmDetailMaterial(navigator: Navigator, viewModel: KpmDetailViewModel, state: KpmDetailUiState) {
    val context = LocalContext.current
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.kpm_detail_title)) },
                navigationIcon = {
                    IconButton(onClick = { navigator.pop() }) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, null)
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
            return@Scaffold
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
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            module?.name ?: state.moduleId,
                            style = MaterialTheme.typography.titleLarge,
                        )
                        val metadata = listOfNotNull(
                            module?.version?.takeIf { it.isNotBlank() },
                            module?.author?.takeIf { it.isNotBlank() },
                        ).joinToString(" · ")
                        if (metadata.isNotBlank()) {
                            Text(metadata, style = MaterialTheme.typography.bodySmall)
                        }
                        Text(
                            stringResource(
                                if (state.module?.loaded == true) R.string.kpm_detail_loaded
                                else R.string.kpm_detail_not_loaded
                            ),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        if (!installed) {
                            Text(
                                stringResource(R.string.kpm_detail_transient),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error,
                            )
                        }
                        module?.description?.takeIf { it.isNotBlank() }?.let {
                            Text(it, style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }
            }

            if (installed) item(key = "autostart") {
                Card(Modifier.fillMaxWidth()) {
                    SegmentedSwitchItem(
                        title = stringResource(R.string.kpm_detail_autostart),
                        summary = stringResource(R.string.kpm_detail_autostart_summary),
                        checked = module?.enabled == true,
                        enabled = module != null && !state.isBusy,
                        onCheckedChange = viewModel::setEnabled,
                    )
                    SegmentedDropdownItem(
                        title = stringResource(R.string.kpm_detail_stage),
                        items = kpmStages,
                        selectedIndex = kpmStages.indexOf(module?.bootStage).coerceAtLeast(0),
                        enabled = module != null && !state.isBusy,
                        onItemSelected = { viewModel.setStage(kpmStages[it]) },
                    )
                }
            }

            if (installed) item(key = "args") {
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        SegmentedTextField(
                            label = stringResource(R.string.kpm_detail_args),
                            value = argsDraft,
                            onValueChange = { argsDraft = it },
                            enabled = module != null && !state.isBusy,
                            lineLimits = TextFieldLineLimits.SingleLine,
                        )
                        OutlinedButton(
                            onClick = { viewModel.setArgs(argsDraft) },
                            enabled = module != null && !state.isBusy && argsDraft != module.args,
                        ) {
                            Text(stringResource(R.string.kpm_detail_save_args))
                        }
                    }
                }
            }

            if (installed) item(key = "config") {
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            stringResource(R.string.kpm_detail_config),
                            style = MaterialTheme.typography.titleMedium,
                        )
                        if (!state.configSupported) {
                            Text(
                                stringResource(R.string.kpm_detail_config_unsupported),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error,
                            )
                        }
                        SegmentedTextField(
                            label = stringResource(R.string.kpm_detail_config_hint),
                            value = state.configText,
                            onValueChange = viewModel::updateConfig,
                            enabled = module != null && !state.isBusy,
                            lineLimits = TextFieldLineLimits.MultiLine(minHeightInLines = 10, maxHeightInLines = 18),
                            textStyle = MaterialTheme.typography.bodySmall.copy(
                                fontFamily = FontFamily.Monospace,
                            ),
                            isError = state.configSize > KPM_CONFIG_LIMIT,
                            supportingContent = {
                                Text("${state.configSize} / $KPM_CONFIG_LIMIT")
                            },
                        )
                        FlowRow(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            OutlinedButton(
                                onClick = { viewModel.saveConfig(context, false) },
                                enabled = !state.isBusy && state.configDirty,
                            ) {
                                Text(stringResource(R.string.kpm_detail_save))
                            }
                            Button(
                                onClick = { viewModel.saveConfig(context, true) },
                                enabled = !state.isBusy && module != null,
                            ) {
                                Text(stringResource(R.string.kpm_detail_save_apply))
                            }
                            OutlinedButton(
                                onClick = viewModel::capture,
                                enabled = !state.isBusy && module?.loaded == true,
                            ) {
                                Text(stringResource(R.string.kpm_detail_capture))
                            }
                            TextButton(
                                onClick = viewModel::clearConfig,
                                enabled = !state.isBusy && state.configExists,
                            ) {
                                Text(stringResource(R.string.kpm_detail_clear))
                            }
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
                    FilledTonalButton(
                        onClick = viewModel::reload,
                        enabled = !state.isBusy && module != null && installed,
                    ) {
                        Text(stringResource(R.string.kpm_detail_reload))
                    }
                    TextButton(
                        onClick = { if (installed) viewModel.uninstall() else viewModel.unload() },
                        enabled = !state.isBusy && module != null,
                        colors = ButtonDefaults.textButtonColors(
                            contentColor = MaterialTheme.colorScheme.error,
                        ),
                    ) {
                        Text(stringResource(R.string.kpm_uninstall))
                    }
                }
            }

            state.error?.let { error ->
                item(key = "error") {
                    Text(error, color = MaterialTheme.colorScheme.error)
                }
            }
            state.message?.let { message ->
                item(key = "message") {
                    Text(message, color = MaterialTheme.colorScheme.primary)
                }
            }
        }
    }
}
