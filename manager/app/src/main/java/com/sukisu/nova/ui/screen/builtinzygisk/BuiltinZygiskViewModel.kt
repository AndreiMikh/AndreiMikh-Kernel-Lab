package com.sukisu.nova.ui.screen.builtinzygisk

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.sukisu.nova.data.repository.ModuleRepository
import com.sukisu.nova.data.repository.ModuleRepositoryImpl
import com.sukisu.nova.ui.util.getBuiltinZygiskConfig
import com.sukisu.nova.ui.util.getBuiltinZygiskStatus
import com.sukisu.nova.ui.util.getInjectedZygiskModules
import com.sukisu.nova.ui.util.getZygiskImplementationInfo
import com.sukisu.nova.ui.util.setBuiltinZygiskConfig
import com.sukisu.nova.ui.util.switchToZygisk
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val zygiskSwitchScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

class BuiltinZygiskViewModel(
    private val moduleRepo: ModuleRepository = ModuleRepositoryImpl()
) : ViewModel() {

    private val _uiState = MutableStateFlow(BuiltinZygiskUiState())
    val uiState = _uiState.asStateFlow()
    private var pendingSwitch: Deferred<Boolean>? = null

    fun load() {
        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true) }
            val status = withContext(Dispatchers.IO) { getBuiltinZygiskStatus() }
            val implementation = withContext(Dispatchers.IO) { getZygiskImplementationInfo() }
            val config = withContext(Dispatchers.IO) { getBuiltinZygiskConfig() }
            val injectedModules = withContext(Dispatchers.IO) { getInjectedZygiskModules() }
            val modulesResult = moduleRepo.getModules()
            val zygiskModules = modulesResult.getOrDefault(emptyList()).filter {
                it.zygisk || it.suppressedByBuiltin
            }
            _uiState.update {
                it.copy(
                    isLoading = false,
                    status = status,
                    implementation = implementation,
                    config = config,
                    injectedModules = injectedModules,
                    zygiskModules = zygiskModules,
                    expandedInjectedId = null
                )
            }
        }
    }

    /** Writes one option, then re-reads config and live status so the UI reflects ksud's state. */
    fun setOption(key: String, value: String, onFailure: () -> Unit) {
        viewModelScope.launch {
            val ok = withContext(Dispatchers.IO) { setBuiltinZygiskConfig(key, value) }
            val config = withContext(Dispatchers.IO) { getBuiltinZygiskConfig() }
            val status = withContext(Dispatchers.IO) { getBuiltinZygiskStatus() }
            _uiState.update { it.copy(config = config, status = status) }
            if (!ok) onFailure()
        }
    }

    fun switchInBackground(target: String, onResult: (Boolean) -> Unit) {
        if (pendingSwitch?.isActive == true) return
        val deferred = zygiskSwitchScope.async {
            val ok = switchToZygisk(target)
            withContext(Dispatchers.Main) { onResult(ok) }
            ok
        }
        pendingSwitch = deferred
    }

    suspend fun awaitPendingSwitch(): Boolean = pendingSwitch?.await() ?: true

    /** Opens or closes the process rows of an injected module. */
    fun toggleInjectedModule(id: String) {
        _uiState.update {
            it.copy(expandedInjectedId = if (it.expandedInjectedId == id) null else id)
        }
    }

    /** Opens or closes the served-module rows of the status card. */
    fun toggleInjectedGroup() {
        _uiState.update { it.copy(injectedGroupExpanded = !it.injectedGroupExpanded) }
    }
}
