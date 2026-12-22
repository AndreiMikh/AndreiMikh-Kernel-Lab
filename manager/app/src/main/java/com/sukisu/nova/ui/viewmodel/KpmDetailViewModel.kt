package com.sukisu.nova.ui.viewmodel

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.sukisu.nova.data.model.KpmConfig
import com.sukisu.nova.data.repository.KpmRepository
import com.sukisu.nova.data.repository.KpmRepositoryImpl
import com.sukisu.nova.ui.screen.kpm.KpmDetailUiState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

class KpmDetailViewModel(
    private val repo: KpmRepository = KpmRepositoryImpl(),
) : ViewModel() {
    private val _uiState = MutableStateFlow(KpmDetailUiState())
    val uiState: StateFlow<KpmDetailUiState> = _uiState.asStateFlow()

    private var boundModuleId: String? = null
    private var loadJob: Job? = null
    private var operationJob: Job? = null

    fun bind(moduleId: String) {
        if (boundModuleId == moduleId && _uiState.value.module != null) return
        boundModuleId = moduleId
        load()
    }

    fun refresh() {
        load()
    }

    private fun load() {
        val moduleId = boundModuleId ?: return
        if (loadJob?.isActive == true) return
        loadJob = viewModelScope.launch {
            _uiState.update {
                it.copy(moduleId = moduleId, isLoading = true, error = null)
            }
            val overview = repo.getModuleOverview().getOrElse { error ->
                if (error is CancellationException) throw error
                _uiState.update {
                    it.copy(isLoading = false, error = error.localizedMessage)
                }
                return@launch
            }
            val module = overview.modules.firstOrNull { it.id == moduleId }
            val config = repo.getConfig(moduleId).getOrElse { KpmConfig() }
            _uiState.update {
                it.copy(
                    moduleId = moduleId,
                    module = module,
                    configText = config.content,
                    originalConfig = config.content,
                    configExists = config.exists,
                    configSupported = overview.configSupported,
                    isLoading = false,
                    error = if (module == null) "KPM module $moduleId is not installed" else null,
                )
            }
        }
    }

    fun updateConfig(text: String) {
        _uiState.update { it.copy(configText = text, message = null) }
    }

    fun setEnabled(enabled: Boolean) = runOperation {
        val moduleId = boundModuleId ?: return@runOperation
        repo.setModule(moduleId, enabled = enabled).getOrThrow()
        load()
    }

    fun setStage(stage: String) = runOperation {
        val moduleId = boundModuleId ?: return@runOperation
        repo.setModule(moduleId, stage = stage).getOrThrow()
        load()
    }

    fun setArgs(args: String) = runOperation {
        val moduleId = boundModuleId ?: return@runOperation
        repo.setModule(moduleId, args = args).getOrThrow()
        load()
    }

    fun saveConfig(context: Context, apply: Boolean) = runOperation {
        val moduleId = boundModuleId ?: return@runOperation
        repo.setConfig(context, moduleId, _uiState.value.configText, apply).getOrThrow()
        val config = repo.getConfig(moduleId).getOrElse { KpmConfig() }
        _uiState.update {
            it.copy(
                originalConfig = config.content,
                configExists = config.exists,
                message = if (apply) "Config saved and applied" else "Config saved",
            )
        }
        if (apply) refresh()
    }

    fun capture() = runOperation {
        val moduleId = boundModuleId ?: return@runOperation
        // The dump already reflects what the module is running with, so this
        // only snapshots it to /data/adb/kpm/config; no unload/reload.
        repo.captureConfig(moduleId, apply = false).getOrThrow()
        val config = repo.getConfig(moduleId).getOrElse { KpmConfig() }
        _uiState.update {
            it.copy(
                configText = config.content,
                originalConfig = config.content,
                configExists = config.exists,
                message = "Captured runtime config",
            )
        }
        refresh()
    }

    fun clearConfig() = runOperation {
        val moduleId = boundModuleId ?: return@runOperation
        repo.clearConfig(moduleId).getOrThrow()
        _uiState.update {
            it.copy(configText = "", originalConfig = "", configExists = false, message = "Config cleared")
        }
    }

    fun reload() = runOperation {
        val moduleId = boundModuleId ?: return@runOperation
        repo.reloadModule(moduleId).getOrThrow()
        _uiState.update { it.copy(message = "Module reloaded") }
        refresh()
    }

    fun uninstall() = runOperation {
        val moduleId = boundModuleId ?: return@runOperation
        repo.uninstallModule(moduleId).getOrThrow()
        _uiState.update { it.copy(finished = true) }
    }

    fun unload() = runOperation {
        val moduleId = boundModuleId ?: return@runOperation
        repo.unloadModule(moduleId).getOrThrow()
        _uiState.update { it.copy(finished = true) }
    }

    private fun runOperation(block: suspend () -> Unit) {
        if (_uiState.value.isBusy) return
        _uiState.update { it.copy(isBusy = true, error = null, message = null) }
        operationJob = viewModelScope.launch {
            try {
                block()
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                _uiState.update { it.copy(error = error.localizedMessage) }
            } finally {
                _uiState.update { it.copy(isBusy = false) }
            }
        }
    }

    override fun onCleared() {
        loadJob?.cancel()
        operationJob?.cancel()
    }
}
