package com.sukisu.nova.ui.viewmodel

import android.os.Build
import android.os.SystemClock
import android.util.Log
import androidx.annotation.RequiresApi
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import com.sukisu.nova.Natives
import com.sukisu.nova.R
import com.sukisu.nova.data.model.Module
import com.sukisu.nova.data.model.ModuleUpdateInfo
import com.sukisu.nova.data.registry.UpdateVerification
import com.sukisu.nova.data.repository.ModuleRepoRepository
import com.sukisu.nova.data.repository.ModuleRepoRepositoryImpl
import com.sukisu.nova.data.repository.ModuleRepository
import com.sukisu.nova.data.repository.ModuleRepositoryImpl
import com.sukisu.nova.data.repository.SettingsRepository
import com.sukisu.nova.data.repository.SettingsRepositoryImpl
import com.sukisu.nova.ksuApp
import com.sukisu.nova.ui.component.SearchStatus
import com.sukisu.nova.ui.screen.module.ModuleConfirmDialogState
import com.sukisu.nova.ui.screen.module.ModuleConfirmRequest
import com.sukisu.nova.ui.screen.module.ModuleEffect
import com.sukisu.nova.ui.screen.module.ModuleNameSort
import com.sukisu.nova.ui.screen.module.ModuleSortOptions
import com.sukisu.nova.ui.screen.module.ModuleUiState
import com.sukisu.nova.ui.screen.module.sortModules
import com.sukisu.nova.ui.util.PinyinUtil
import com.sukisu.nova.ui.util.hasMagisk
import com.sukisu.nova.ui.util.readBody
import okhttp3.Request
import org.json.JSONArray
import kotlin.time.Duration.Companion.milliseconds
import com.sukisu.nova.ui.util.toggleModule as toggleModuleUtil
import com.sukisu.nova.ui.util.undoUninstallModule as undoUninstallModuleUtil
import com.sukisu.nova.ui.util.uninstallModule as uninstallModuleUtil

@RequiresApi(Build.VERSION_CODES.Q)
class ModuleViewModel(
    private val repo: ModuleRepository = ModuleRepositoryImpl(),
    private val settingsRepo: SettingsRepository = SettingsRepositoryImpl(),
    private val registryRepo: ModuleRepoRepository = ModuleRepoRepositoryImpl(),
    private val listDispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val elapsedRealtime: () -> Long = SystemClock::elapsedRealtime,
    scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
) : ViewModel(scope) {

    companion object {
        private const val TAG = "ModuleViewModel"
        private const val UPDATE_RETRY_INTERVAL_MILLIS = 60_000L
    }

    enum class UpdateCheck { Skip, Background, Await, Force }

    private data class ModuleUpdateSignature(
        val updateJson: String,
        val versionCode: Long,
        val enabled: Boolean,
        val update: Boolean,
        val remove: Boolean
    )

    private data class ModuleUpdateCheckResult(
        val signature: ModuleUpdateSignature,
        val retryAt: Long?,
    )

    private class ModuleUpdateRequest(
        val module: Module,
        val signature: ModuleUpdateSignature,
        val result: Deferred<ModuleUpdateInfo?>,
    )

    private val _uiState = MutableStateFlow(ModuleUiState())
    val uiState: StateFlow<ModuleUiState> = _uiState.asStateFlow()

    // One-shot UI events (toast/snackbar): buffered Channel, never dropped/duplicated/overwritten
    private val _moduleEvent = Channel<ModuleEffect>(Channel.BUFFERED)
    val moduleEvent: Flow<ModuleEffect> = _moduleEvent.receiveAsFlow()

    // Serialize list snapshots, computation and publication across refresh, sorting and search.
    private val listMutex = Mutex()
    private val updateChecks = mutableMapOf<String, ModuleUpdateCheckResult>()

    // Entries are invalidated when a changed module list is published.
    private val updateInfoInFlight = mutableMapOf<String, ModuleUpdateRequest>()

    private var fetchJob: Job? = null
    private var searchJob: Job? = null
    private var confirmationJob: Job? = null
    private var appliedSearchText = ""

    private var refreshVersion = 0L
    private var loadedRefreshVersion = 0L

    val isNeedRefresh: Boolean
        get() = refreshVersion != loadedRefreshVersion

    init {
        initializePreferences()
    }

    fun markNeedRefresh() {
        refreshVersion++
    }

    fun refreshOnResume() {
        val state = _uiState.value
        val needsRefresh = isNeedRefresh
        if (state.isRefreshing && !needsRefresh) return

        val reload = !state.hasLoaded || needsRefresh
        fetchModuleList(updateCheck = if (reload) UpdateCheck.Await else UpdateCheck.Background, resort = reload)
    }

    fun initializePreferences() {
        viewModelScope.launch { publishModuleList() }
    }

    fun toggleSortActionFirst() {
        val newValue = !_uiState.value.sortActionFirst
        disableManualSort()
        settingsRepo.moduleSortActionFirst = newValue
        _uiState.update { it.copy(sortActionFirst = newValue) }
        initializePreferences()
    }

    fun toggleSortEnabledFirst() {
        val newValue = !_uiState.value.sortEnabledFirst
        disableManualSort()
        settingsRepo.moduleSortEnabledFirst = newValue
        _uiState.update { it.copy(sortEnabledFirst = newValue) }
        initializePreferences()
    }

    fun toggleSortWebUiFirst() {
        val newValue = !_uiState.value.sortWebUiFirst
        disableManualSort()
        settingsRepo.moduleSortWebUiFirst = newValue
        _uiState.update { it.copy(sortWebUiFirst = newValue) }
        initializePreferences()
    }

    fun toggleSortZygiskFirst() {
        val newValue = !_uiState.value.sortZygiskFirst
        disableManualSort()
        settingsRepo.moduleSortZygiskFirst = newValue
        _uiState.update { it.copy(sortZygiskFirst = newValue) }
        initializePreferences()
    }

    fun toggleSortMetamoduleFirst() {
        val newValue = !_uiState.value.sortMetamoduleFirst
        disableManualSort()
        settingsRepo.moduleSortMetamoduleFirst = newValue
        _uiState.update { it.copy(sortMetamoduleFirst = newValue) }
        initializePreferences()
    }

    fun setSortNameOrder(order: ModuleNameSort) {
        val newValue = if (_uiState.value.sortNameOrder == order) ModuleNameSort.DEFAULT else order
        disableManualSort()
        settingsRepo.moduleSortNameOrder = newValue.name
        _uiState.update { it.copy(sortNameOrder = newValue) }
        initializePreferences()
    }

    fun toggleSortManual() {
        val newValue = !_uiState.value.sortManual
        val previousOrder = _uiState.value.manualOrder
        if (newValue) {
            clearAutomaticSort()
        }
        settingsRepo.moduleSortManual = newValue
        _uiState.update {
            val manualOrder = if (newValue && it.manualOrder.isEmpty()) {
                it.moduleList.map(Module::id)
            } else {
                it.manualOrder
            }
            it.copy(sortManual = newValue, manualOrder = manualOrder)
        }
        if (_uiState.value.manualOrder != previousOrder) {
            persistManualOrder(_uiState.value.manualOrder)
        }
        initializePreferences()
    }

    fun moveModule(from: Module, to: Module) {
        if (!_uiState.value.sortManual) return
        _uiState.update { state ->
            val fromIndex = state.moduleList.indexOfFirst { it.id == from.id }
            val toIndex = state.moduleList.indexOfFirst { it.id == to.id }
            if (fromIndex == -1 || toIndex == -1 || fromIndex == toIndex) return@update state
            val reordered = state.moduleList.toMutableList().apply {
                add(toIndex, removeAt(fromIndex))
            }
            state.copy(
                moduleList = reordered,
                manualOrder = reordered.map(Module::id),
            )
        }
    }

    fun commitManualOrder() {
        if (!_uiState.value.sortManual) return
        persistManualOrder(_uiState.value.manualOrder)
    }

    private fun disableManualSort() {
        if (!_uiState.value.sortManual) return
        settingsRepo.moduleSortManual = false
        _uiState.update { it.copy(sortManual = false) }
    }

    private fun clearAutomaticSort() {
        val state = _uiState.value
        val hasAutomaticSort = state.sortActionFirst || state.sortEnabledFirst ||
                state.sortWebUiFirst || state.sortZygiskFirst || state.sortMetamoduleFirst ||
                state.sortNameOrder != ModuleNameSort.DEFAULT
        if (!hasAutomaticSort) return
        settingsRepo.moduleSortActionFirst = false
        settingsRepo.moduleSortEnabledFirst = false
        settingsRepo.moduleSortWebUiFirst = false
        settingsRepo.moduleSortZygiskFirst = false
        settingsRepo.moduleSortMetamoduleFirst = false
        settingsRepo.moduleSortNameOrder = ModuleNameSort.DEFAULT.name
        _uiState.update {
            it.copy(
                sortActionFirst = false,
                sortEnabledFirst = false,
                sortWebUiFirst = false,
                sortZygiskFirst = false,
                sortMetamoduleFirst = false,
                sortNameOrder = ModuleNameSort.DEFAULT,
            )
        }
    }

    private fun parseManualOrder(raw: String): List<String> = runCatching {
        val array = JSONArray(raw)
        buildList {
            for (index in 0 until array.length()) {
                array.optString(index).takeIf { it.isNotEmpty() }?.let(::add)
            }
        }
    }.getOrDefault(emptyList())

    private fun persistManualOrder(order: List<String>) {
        settingsRepo.moduleManualOrder = JSONArray(order).toString()
    }

    fun refreshEnvironmentState() {
        viewModelScope.launch {
            val magiskInstalled = withContext(Dispatchers.IO) { hasMagisk() }
            val isSafeMode = Natives.isSafeMode
            if (magiskInstalled) {
                searchJob?.cancel()
                searchJob = null
                appliedSearchText = ""
            }
            _uiState.update {
                it.copy(
                    magiskInstalled = magiskInstalled,
                    searchStatus = if (magiskInstalled) it.searchStatus.copy(
                        searchText = "",
                        current = SearchStatus.Status.COLLAPSED,
                        resultStatus = SearchStatus.ResultStatus.DEFAULT,
                    ) else it.searchStatus,
                    searchResults = if (magiskInstalled) emptyList() else it.searchResults,
                    isSafeMode = isSafeMode,
                )
            }
        }
    }

    fun updateSearchStatus(status: SearchStatus) {
        if (_uiState.value.magiskInstalled) return
        val text = status.searchText
        val textChanged = _uiState.value.searchStatus.searchText != text
        val cleared = textChanged && text.isEmpty()
        if (cleared) appliedSearchText = ""
        _uiState.update { state ->
            state.copy(
                searchStatus = status.copy(
                    resultStatus = if (cleared) SearchStatus.ResultStatus.DEFAULT else state.searchStatus.resultStatus,
                ),
                searchResults = if (cleared) emptyList() else state.searchResults,
            )
        }
        if (textChanged) {
            searchJob?.cancel()
            searchJob = if (text.isEmpty()) null else viewModelScope.launch {
                delay(SEARCH_DEBOUNCE_MILLIS.milliseconds)
                applySearchText(text)
            }
        }
    }

    fun updateSearchText(text: String) {
        updateSearchStatus(_uiState.value.searchStatus.copy(searchText = text))
    }

    private fun filterModules(modules: List<Module>, text: String): List<Module> {
        if (text.isEmpty()) return emptyList()

        return modules.filter {
            it.id.contains(text, true) || it.name.contains(text, true) ||
                    it.description.contains(text, true) || it.author.contains(text, true) ||
                    PinyinUtil.toPinyin(it.name).contains(text, true)
        }
    }

    private suspend fun applySearchText(text: String) = listMutex.withLock {
        val state = _uiState.value
        val results = withContext(listDispatcher) { searchModules(state.modules, text, state) }
        appliedSearchText = text
        _uiState.update { it.withSearchResults(text, results) }
    }

    private fun searchModules(modules: List<Module>, text: String, state: ModuleUiState): List<Module> {
        val matches = filterModules(modules, text)
        return if (matches.size > 1) sortModules(matches, state.sortOptions()) else matches
    }

    private suspend fun publishModuleList(modules: List<Module>? = null, resort: Boolean = true) = listMutex.withLock {
        val state = _uiState.value
        val preferences = state.copy(
            checkModuleUpdate = settingsRepo.checkModuleUpdate,
            sortEnabledFirst = settingsRepo.moduleSortEnabledFirst,
            sortActionFirst = settingsRepo.moduleSortActionFirst,
            sortWebUiFirst = settingsRepo.moduleSortWebUiFirst,
            sortZygiskFirst = settingsRepo.moduleSortZygiskFirst,
            sortMetamoduleFirst = settingsRepo.moduleSortMetamoduleFirst,
            sortNameOrder = ModuleNameSort.fromStored(settingsRepo.moduleSortNameOrder),
            sortManual = settingsRepo.moduleSortManual,
            manualOrder = parseManualOrder(settingsRepo.moduleManualOrder),
        )
        val sortChanged = preferences.sortOptions() != state.sortOptions()
        if (modules == null && !sortChanged) {
            if (preferences.checkModuleUpdate != state.checkModuleUpdate) {
                _uiState.update { it.copy(checkModuleUpdate = preferences.checkModuleUpdate) }
            }
            return@withLock
        }

        val newModules = modules ?: state.modules
        val searchText = appliedSearchText
        val shouldSort = sortChanged || resort || state.moduleList.isEmpty()
        val (orderedModules, searchResults) = withContext(listDispatcher) {
            val ordered = if (shouldSort) {
                sortModules(newModules, preferences.sortOptions())
            } else {
                preserveModuleOrder(state.moduleList, newModules)
            }
            val matches = filterModules(ordered, searchText)
            ordered to if (shouldSort) matches else preserveModuleOrder(state.searchResults, matches)
        }
        val updateInfo = if (modules != null && modules != state.modules) {
            retainCurrentModuleUpdates(modules)
        } else {
            _uiState.value.updateInfo
        }

        val manualOrder = if (preferences.sortManual && orderedModules.isNotEmpty()) {
            orderedModules.map(Module::id)
        } else {
            preferences.manualOrder
        }
        if (preferences.sortManual && manualOrder != preferences.manualOrder) {
            persistManualOrder(manualOrder)
        }

        _uiState.update {
            val updated = it.copy(
                hasLoaded = it.hasLoaded || modules != null,
                modules = newModules,
                moduleList = orderedModules,
                updateInfo = updateInfo,
                checkModuleUpdate = preferences.checkModuleUpdate,
                sortEnabledFirst = preferences.sortEnabledFirst,
                sortActionFirst = preferences.sortActionFirst,
                sortWebUiFirst = preferences.sortWebUiFirst,
                sortZygiskFirst = preferences.sortZygiskFirst,
                sortMetamoduleFirst = preferences.sortMetamoduleFirst,
                sortNameOrder = preferences.sortNameOrder,
                sortManual = preferences.sortManual,
                manualOrder = manualOrder,
            )
            // Clearing the search while computing the list must leave the results empty.
            if (appliedSearchText == searchText) updated.withSearchResults(searchText, searchResults) else updated
        }
    }

    private fun preserveModuleOrder(previous: List<Module>, modules: List<Module>): List<Module> {
        if (previous.isEmpty() || modules.isEmpty()) return modules

        val remaining = modules.associateByTo(LinkedHashMap(modules.size)) { it.id }
        return buildList(modules.size) {
            previous.forEach { module -> remaining.remove(module.id)?.let { add(it) } }
            addAll(remaining.values)
        }
    }

    private fun ModuleUiState.withSearchResults(text: String, results: List<Module>): ModuleUiState {
        return copy(
            searchResults = results,
            searchStatus = searchStatus.copy(resultStatus = searchResultStatusFor(text, results.isEmpty())),
        )
    }

    private fun ModuleUiState.sortOptions() = ModuleSortOptions(
        enabledFirst = sortEnabledFirst,
        metamoduleFirst = sortMetamoduleFirst,
        zygiskFirst = sortZygiskFirst,
        webUiFirst = sortWebUiFirst,
        actionFirst = sortActionFirst,
        nameOrder = sortNameOrder,
        manual = sortManual,
        manualOrder = manualOrder,
    )

    private suspend fun loadModuleList(resort: Boolean): Boolean {
        val parsedModules = repo.getModules().getOrElse {
            if (it is CancellationException) throw it
            Log.e(TAG, "fetchModuleList: ", it)
            return false
        }

        publishModuleList(parsedModules, resort)
        return true
    }

    fun fetchModuleList(updateCheck: UpdateCheck = UpdateCheck.Background, resort: Boolean = true) {
        val requestedRefreshVersion = refreshVersion
        fetchJob?.cancel()
        _uiState.update { it.copy(isRefreshing = true) }
        fetchJob = viewModelScope.launch {
            try {
                val start = SystemClock.elapsedRealtime()

                if (!loadModuleList(resort)) return@launch
                loadedRefreshVersion = requestedRefreshVersion

                if (_uiState.value.checkModuleUpdate) {
                    when (updateCheck) {
                        UpdateCheck.Skip -> Unit
                        UpdateCheck.Background -> viewModelScope.launch { syncModuleUpdateInfo() }
                        UpdateCheck.Await -> syncModuleUpdateInfo()
                        UpdateCheck.Force -> syncModuleUpdateInfo(force = true)
                    }
                }

                Log.i(TAG, "load cost: ${SystemClock.elapsedRealtime() - start}, modules: ${_uiState.value.modules}")
            } finally {
                // A cancelled fetch must not clear the replacement fetch's loading state.
                if (isActive) _uiState.update { it.copy(isRefreshing = false) }
            }
        }
    }

    private fun Module.toSignature(): ModuleUpdateSignature {
        return ModuleUpdateSignature(
            updateJson = updateJson,
            versionCode = versionCode,
            enabled = enabled,
            update = update,
            remove = remove
        )
    }

    private fun retainCurrentModuleUpdates(modules: List<Module>): Map<String, ModuleUpdateInfo> {
        if (updateChecks.isEmpty() && updateInfoInFlight.isEmpty()) return _uiState.value.updateInfo

        val byId = modules.associateBy { it.id }
        val outdated = updateInfoInFlight.values.filter { request ->
            byId[request.module.id]?.toSignature() != request.signature
        }
        outdated.forEach { updateInfoInFlight.remove(it.module.id) }
        outdated.forEach { it.result.cancel() }
        val removed = updateChecks.entries.removeAll { (id, check) ->
            byId[id]?.toSignature() != check.signature
        }
        val updateInfo = _uiState.value.updateInfo
        return if (removed) updateInfo.filterKeys { it in updateChecks } else updateInfo
    }

    private suspend fun syncModuleUpdateInfo(force: Boolean = false) = coroutineScope {
        val now = elapsedRealtime()
        val requests = _uiState.value.modules.mapNotNull { module ->
            val id = module.id
            val previous = updateChecks[id]
            val canReuseCheck = previous != null && (previous.retryAt == null || now < previous.retryAt)
            if (!force && (canReuseCheck || updateInfoInFlight[id]?.result?.isCancelled == false)) {
                null
            } else {
                val result = async(start = CoroutineStart.LAZY) {
                    repo.checkUpdate(module).getOrElse {
                        if (it is CancellationException) throw it
                        null
                    }
                }
                ModuleUpdateRequest(module, module.toSignature(), result).also { request ->
                    updateInfoInFlight.put(id, request)?.result?.cancel()
                }
            }
        }
        if (requests.isEmpty()) return@coroutineScope

        try {
            requests.forEach { it.result.start() }
            requests.forEach { it.result.join() }

            val changedEntries = requests.mapNotNull { request ->
                val id = request.module.id
                if (updateInfoInFlight[id] !== request || request.result.isCancelled) return@mapNotNull null
                val info = request.result.await()
                val retryAt = if (info == null) elapsedRealtime() + UPDATE_RETRY_INTERVAL_MILLIS else null
                updateChecks[id] = ModuleUpdateCheckResult(request.signature, retryAt)
                info?.let { id to it }
            }

            if (changedEntries.isNotEmpty()) {
                _uiState.update { state -> state.copy(updateInfo = state.updateInfo + changedEntries) }
            }
        } finally {
            requests.forEach { request ->
                val id = request.module.id
                if (updateInfoInFlight[id] === request) updateInfoInFlight.remove(id)
            }
        }
    }

    suspend fun requestUpdateConfirmation(module: Module, updateInfo: ModuleUpdateInfo) = coroutineScope {
        confirmationJob?.cancel()
        val job = coroutineContext.job
        confirmationJob = job
        try {
            val verification = registryRepo.resolveUpdate(
                moduleId = module.id,
                updateJsonUrl = module.updateJson,
                zipUrl = updateInfo.downloadUrl,
                versionCode = updateInfo.versionCode,
            )
            if (verification is UpdateVerification.Rejected) {
                Log.w(TAG, "refusing update of ${module.id}: ${verification.reason}")
                emitEffect(ModuleEffect.Toast(ksuApp.getString(R.string.module_update_unverifiable, module.name)))
                return@coroutineScope
            }
            val dialogState = buildUpdateConfirmDialogState(module, updateInfo, verification)
            _uiState.update { it.copy(confirmDialogState = dialogState) }
        } finally {
            if (confirmationJob === job) confirmationJob = null
        }
    }

    fun requestUninstallConfirmation(module: Module) {
        confirmationJob?.cancel()
        val res = ksuApp.resources
        _uiState.update {
            it.copy(
                confirmDialogState = ModuleConfirmDialogState(
                    request = ModuleConfirmRequest.Uninstall(module),
                    title = res.getString(R.string.module),
                    content = (if (module.metamodule) res.getString(R.string.metamodule_uninstall_confirm) else res.getString(R.string.module_uninstall_confirm)).format(
                        module.name
                    ),
                    confirm = res.getString(R.string.uninstall),
                    dismiss = res.getString(android.R.string.cancel),
                )
            )
        }
    }

    fun dismissConfirmRequest() {
        confirmationJob?.cancel()
        _uiState.update { it.copy(confirmDialogState = null) }
    }

    fun emitEffect(effect: ModuleEffect) {
        _moduleEvent.trySend(effect)
    }

    fun toggleModule(module: Module) {
        viewModelScope.launch {
            val res = ksuApp.resources
            val success = withContext(Dispatchers.IO) {
                toggleModuleUtil(module.id, !module.enabled)
            }
            if (success) {
                fetchModuleList(updateCheck = UpdateCheck.Await, resort = false)
                emitEffect(ModuleEffect.SnackBar(res.getString(R.string.reboot_to_apply)))
            } else {
                val message = if (module.enabled) R.string.module_failed_to_disable else R.string.module_failed_to_enable
                emitEffect(ModuleEffect.SnackBar(res.getString(message).format(module.name)))
            }
        }
    }

    fun uninstallModule(module: Module) {
        dismissConfirmRequest()
        viewModelScope.launch {
            val res = ksuApp.resources
            val success = withContext(Dispatchers.IO) {
                uninstallModuleUtil(module.id)
            }
            if (success) {
                fetchModuleList(updateCheck = UpdateCheck.Await, resort = false)
            }
            emitEffect(
                ModuleEffect.SnackBar(
                    res.getString(
                        if (success) R.string.module_uninstall_success else R.string.module_uninstall_failed
                    ).format(module.name)
                )
            )
        }
    }

    fun undoUninstallModule(module: Module) {
        viewModelScope.launch {
            val res = ksuApp.resources
            val success = withContext(Dispatchers.IO) {
                undoUninstallModuleUtil(module.id)
            }
            if (success) {
                fetchModuleList(updateCheck = UpdateCheck.Await, resort = false)
            }
            emitEffect(
                ModuleEffect.SnackBar(
                    res.getString(
                        if (success) R.string.module_undo_uninstall_success else R.string.module_undo_uninstall_failed
                    ).format(module.name)
                )
            )
        }
    }

    private suspend fun buildUpdateConfirmDialogState(
        module: Module,
        updateInfo: ModuleUpdateInfo,
        verification: UpdateVerification,
    ): ModuleConfirmDialogState {
        val res = ksuApp.resources
        val changelogUrl = updateInfo.changelog

        var changelog = ""
        var html = false
        // Registry-hosted content is always shown in the restricted (JavaScript-off) renderer.
        var restricted = false

        withContext(Dispatchers.IO) {
            if (verification is UpdateVerification.Registry) {
                // A registry release: only ever show the registry's own release notes.
                verification.release.changelogHtml?.takeIf { it.isNotBlank() }?.let {
                    changelog = it
                    html = true
                    restricted = true
                }
                if (changelog.isBlank() && registryRepo.isRegistryUrl(changelogUrl)) {
                    registryRepo.fetchRegistryText(changelogUrl)?.let {
                        changelog = it
                        restricted = true
                    }
                }
                return@withContext
            }
            if (changelogUrl.isBlank()) return@withContext
            if (changelogUrl.startsWith("#") && changelogUrl.contains('@')) {
                val parts = changelogUrl.substring(1).split('@', limit = 2)
                if (parts.size == 2) {
                    registryRepo.fetchChangelogHtml(parts[0], parts[1])?.let {
                        changelog = it
                        html = true
                        restricted = true
                    }
                }
                return@withContext
            }
            if (registryRepo.isRegistryUrl(changelogUrl)) {
                registryRepo.fetchRegistryText(changelogUrl)?.let {
                    changelog = it
                    restricted = true
                }
                return@withContext
            }
            changelog = runCatching {
                ksuApp.okhttpClient.newCall(
                    Request.Builder().url(changelogUrl).build()
                ).readBody { it.string() }
            }.getOrElse {
                if (it is CancellationException) throw it
                ""
            }
        }

        val registry = verification as? UpdateVerification.Registry
        return ModuleConfirmDialogState(
            request = ModuleConfirmRequest.Update(
                module = module,
                downloadUrl = registry?.zipUrl ?: updateInfo.downloadUrl,
                fileName = "${module.name}-${updateInfo.version}.zip",
                expected = registry?.expected,
            ),
            title = if (changelog.isNotBlank()) res.getString(R.string.module_changelog) else res.getString(R.string.module_update),
            content = changelog.ifBlank { res.getString(R.string.module_start_downloading).format(module.name) },
            markdown = changelog.isNotBlank() && !html,
            html = changelog.isNotBlank() && html,
            restricted = changelog.isNotBlank() && restricted,
            confirm = res.getString(R.string.module_update),
        )
    }
}
