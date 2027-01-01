package com.sukisu.nova.ui.screen.kernelmodules

import android.content.res.Resources
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import com.sukisu.nova.R
import com.sukisu.nova.parseKernelVersion
import com.sukisu.nova.ui.LocalUiMode
import com.sukisu.nova.ui.UiMode
import com.sukisu.nova.ui.component.dialog.rememberConfirmDialog
import com.sukisu.nova.ui.navigation3.LocalNavigator
import com.sukisu.nova.ui.util.KoArchiveCandidate
import com.sukisu.nova.ui.util.KoProbeFailure
import com.sukisu.nova.ui.util.KoProbeResult
import com.sukisu.nova.ui.util.KoStageResult
import com.sukisu.nova.ui.util.extractKoArchiveCandidate
import com.sukisu.nova.ui.util.getFileName
import com.sukisu.nova.ui.util.probeKoModule
import com.sukisu.nova.ui.util.readKoArchiveParams
import com.sukisu.nova.ui.util.scanKoArchive
import com.sukisu.nova.ui.util.stagePickedKoFile
import com.sukisu.nova.ui.util.vermagicKernelLine
import com.sukisu.nova.ui.util.vermagicKmi
import com.sukisu.nova.ui.util.vermagicKmiOrLine
import com.sukisu.nova.ui.util.vermagicMatchesKernel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

@Immutable
internal data class KmodEditorState(
    val editing: Boolean = false,
    val original: KmodEntry? = null,
    /** Distinguishes async pick results from stale ones. */
    val pickId: Long = 0,
    /** Picked .ko (or .ko extracted from an archive) staged in the app cache. */
    val stagedPath: String = "",
    /** Staged archive while the user chooses one of several .ko entries. */
    val archivePath: String = "",
    val archiveChoices: List<KoArchiveCandidate> = emptyList(),
    val fileName: String = "",
    val probing: Boolean = false,
    val probe: KoProbeResult? = null,
    val name: String = "",
    val method: KmodLoadMethod = KmodLoadMethod.KSUD,
    val command: String = "",
    val params: String = "",
    /** Load parameters were taken from the archive rather than typed by the user. */
    val paramsImported: Boolean = false,
    val bootStage: KmodBootStage = KmodBootStage.OFF,
    val loadNow: Boolean = true,
    val installing: Boolean = false,
    val duplicate: Boolean = false,
    val error: String? = null,
)

@Immutable
internal data class KmodPendingRemoval(
    val name: String,
    val managed: Boolean,
    val dependents: List<String>,
    /** A module owned by SukiSU itself; unloading it is allowed but discouraged. */
    val self: Boolean = false,
)

@Immutable
internal data class KernelModuleInstallerUiState(
    val snapshot: KmodSnapshot? = null,
    val managed: List<KmodManagedItem> = emptyList(),
    val selfModules: List<KmodSelfItem> = emptyList(),
    val unmanaged: List<KmodUnmanagedItem> = emptyList(),
    val blocked: List<String> = emptyList(),
    val blockedSource: KmodBlockedSource = KmodBlockedSource.NONE,
    val sukisuBlocked: Set<String> = emptySet(),
    val graph: KmodDependencyGraph? = null,
    val isLoading: Boolean = true,
    val failed: Boolean = false,
    val busy: Boolean = false,
    val query: String = "",
    val showSystemUnmanaged: Boolean = false,
    val expanded: Set<String> = emptySet(),
    val unmanagedExpanded: Boolean = false,
    val expandedUnmanaged: Set<String> = emptySet(),
    val editor: KmodEditorState? = null,
    val pendingRemoval: KmodPendingRemoval? = null,
) {
    val visibleManaged: List<KmodManagedItem>
        get() = filterKmodManagedItems(managed, query)

    val visibleUnmanaged: List<KmodUnmanagedItem>
        get() = filterKmodUnmanagedItems(unmanaged, query, showSystemUnmanaged)

    val visibleBlocked: List<String>
        get() = filterKmodBlockedNames(blocked, query)

    val hiddenSystemUnmanaged: Int
        get() = unmanaged.count { it.system }
}

@Immutable
internal data class KernelModuleInstallerActions(
    val onBack: () -> Unit = {},
    val onRefresh: () -> Unit = {},
    val onSearchQueryChange: (String) -> Unit = {},
    val onClearSearch: () -> Unit = {},
    val onToggleExpanded: (String) -> Unit = {},
    val onToggleUnmanagedSection: () -> Unit = {},
    val onToggleSystemUnmanaged: () -> Unit = {},
    val onToggleUnmanagedItem: (String) -> Unit = {},
    val onLoad: (String) -> Unit = {},
    val onUnload: (String) -> Unit = {},
    val onEdit: (KmodEntry) -> Unit = {},
    val onRemove: (String, Boolean) -> Unit = { _, _ -> },
    val onRemoveSelf: (String) -> Unit = {},
    val onInstall: () -> Unit = {},
    val onPickFile: () -> Unit = {},
    val onSelectArchiveEntry: (String) -> Unit = {},
    val onEditorChange: (KmodEditorState) -> Unit = {},
    val onDismissEditor: () -> Unit = {},
    val onSubmitEditor: () -> Unit = {},
)

@Composable
fun KernelModuleInstallerScreen() {
    val navigator = LocalNavigator.current
    val context = LocalContext.current
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    val repository = remember { KernelModuleInstallerRepository() }
    var state by remember { mutableStateOf(KernelModuleInstallerUiState()) }

    fun applySnapshot(snapshot: KmodSnapshot) {
        val graph = KmodDependencyGraph.build(snapshot)
        state = state.copy(
            snapshot = snapshot,
            managed = snapshot.managedItems(),
            selfModules = snapshot.selfItems(graph),
            unmanaged = snapshot.unmanagedItems(graph),
            blocked = snapshot.blocked,
            blockedSource = snapshot.blockedSource,
            sukisuBlocked = snapshot.blockedBySukisu,
            graph = graph,
            isLoading = false,
            failed = false,
        )
    }

    suspend fun reloadSnapshot() {
        try {
            applySnapshot(repository.snapshot())
        } catch (_: Exception) {
            // A refresh right after an operation must not replace the visible
            // failure with a generic error state; the next manual refresh will.
        }
    }

    fun refresh() {
        scope.launch {
            state = state.copy(isLoading = state.snapshot == null, failed = false)
            try {
                applySnapshot(repository.snapshot())
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                state = state.copy(isLoading = false, failed = state.snapshot == null)
            }
        }
    }

    fun showToast(message: String) {
        Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
    }

    fun runOperation(
        successMessage: String?,
        operation: suspend () -> KmodOperationResult,
    ) {
        if (state.busy) return
        state = state.copy(busy = true)
        scope.launch {
            val result = try {
                operation()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                KmodOperationResult(false, e.message)
            }
            state = state.copy(busy = false)
            reloadSnapshot()
            if (result.ok) {
                if (successMessage != null) showToast(successMessage)
            } else {
                val detail = result.message.orEmpty()
                showToast(
                    if (result.rebootRequired) {
                        resources.getString(R.string.kmod_toast_reboot_required, detail)
                    } else {
                        resources.getString(R.string.kmod_toast_failed, detail)
                    },
                )
            }
        }
    }

    fun discardEditorFiles(editor: KmodEditorState?) {
        editor ?: return
        editor.stagedPath.takeIf { it.isNotBlank() }?.let { File(it).delete() }
        editor.archivePath.takeIf { it.isNotBlank() }?.let { File(it).delete() }
    }

    fun openInstallEditor() {
        if (state.busy || state.snapshot == null) return
        discardEditorFiles(state.editor)
        state = state.copy(
            editor = KmodEditorState(
                method = if (state.snapshot?.ksudPath != null) {
                    KmodLoadMethod.KSUD
                } else {
                    KmodLoadMethod.SYSTEM
                },
            ),
        )
    }

    suspend fun applyStagedKo(file: File, fileName: String, pickId: Long) {
        val probe = withContext(Dispatchers.IO) { probeKoModule(file) }
        val current = state.editor
        if (current?.pickId != pickId) {
            file.delete()
            return
        }
        val name = probe.info?.name?.let(::canonicalKmodName)
            ?: kmodNameFromFileName(fileName)
        val duplicate = state.snapshot?.manifest?.modules?.any { it.name == name } == true
        state = state.copy(
            editor = current.copy(
                probing = false,
                probe = probe,
                name = name,
                duplicate = duplicate,
                stagedPath = file.absolutePath,
            ),
        )
    }

    suspend fun applyArchiveCandidate(
        archive: File,
        candidate: KoArchiveCandidate,
        pickId: Long,
    ) {
        val extracted = withContext(Dispatchers.IO) {
            val file = extractKoArchiveCandidate(context, archive, candidate.path)
            if (file == null) null else file to readKoArchiveParams(archive, candidate)
        }
        val current = state.editor
        if (current?.pickId != pickId) {
            extracted?.first?.delete()
            archive.delete()
            return
        }
        archive.delete()
        if (extracted == null) {
            state = state.copy(
                editor = current.copy(
                    probing = false,
                    error = resources.getString(R.string.kmod_editor_warn_unreadable),
                ),
            )
            return
        }
        val (file, params) = extracted
        val name = candidate.info.name?.let(::canonicalKmodName)
            ?: kmodNameFromFileName(candidate.fileName)
        val duplicate = state.snapshot?.manifest?.modules?.any { it.name == name } == true
        state = state.copy(
            editor = current.copy(
                probing = false,
                error = null,
                archivePath = "",
                archiveChoices = emptyList(),
                stagedPath = file.absolutePath,
                fileName = candidate.fileName,
                probe = KoProbeResult(info = candidate.info),
                name = name,
                duplicate = duplicate,
                params = params.ifBlank { current.params },
                paramsImported = params.isNotBlank(),
            ),
        )
    }

    fun probePickedFile(uri: Uri) {
        if (state.busy) return
        val fileName = uri.getFileName(context) ?: "module.ko"
        val snapshot = state.snapshot
        val previous = state.editor
        discardEditorFiles(previous)
        val pickId = System.nanoTime()
        state = state.copy(
            editor = KmodEditorState(
                pickId = pickId,
                fileName = fileName,
                probing = true,
                method = previous?.method ?: if (snapshot?.ksudPath != null) {
                    KmodLoadMethod.KSUD
                } else {
                    KmodLoadMethod.SYSTEM
                },
                command = previous?.command.orEmpty(),
                params = previous?.params.orEmpty(),
                bootStage = previous?.bootStage ?: KmodBootStage.OFF,
                loadNow = previous?.loadNow ?: true,
            ),
        )
        scope.launch {
            val staged = withContext(Dispatchers.IO) { stagePickedKoFile(context, uri, fileName) }
            val current = state.editor
            if (current?.pickId != pickId) {
                if (staged is KoStageResult.Ok) staged.file.delete()
                return@launch
            }
            when (staged) {
                KoStageResult.Unreadable -> {
                    state = state.copy(
                        editor = current.copy(
                            probing = false,
                            error = resources.getString(R.string.kmod_editor_warn_unreadable),
                        ),
                    )
                }

                KoStageResult.TooLarge -> {
                    state = state.copy(
                        editor = current.copy(
                            probing = false,
                            probe = KoProbeResult(failure = KoProbeFailure.TOO_LARGE),
                        ),
                    )
                }

                is KoStageResult.Ok -> {
                    if (!staged.isZip) {
                        applyStagedKo(staged.file, fileName, pickId)
                        return@launch
                    }
                    val kernelRelease = state.snapshot?.kernelRelease.orEmpty()
                    val candidates = withContext(Dispatchers.IO) {
                        scanKoArchive(staged.file, kernelRelease)
                    }
                    val afterScan = state.editor
                    if (afterScan?.pickId != pickId) {
                        staged.file.delete()
                        return@launch
                    }
                    if (candidates.isEmpty()) {
                        staged.file.delete()
                        state = state.copy(
                            editor = afterScan.copy(
                                probing = false,
                                error = resources.getString(R.string.kmod_archive_empty),
                            ),
                        )
                        return@launch
                    }
                    val matching = candidates.filter { it.matches }
                    val only = when {
                        matching.size == 1 -> matching.first()
                        matching.isEmpty() && candidates.size == 1 -> candidates.first()
                        else -> null
                    }
                    if (only != null) {
                        applyArchiveCandidate(staged.file, only, pickId)
                    } else {
                        state = state.copy(
                            editor = afterScan.copy(
                                probing = false,
                                archivePath = staged.file.absolutePath,
                                archiveChoices = matching.ifEmpty {
                                    candidates
                                },
                            ),
                        )
                    }
                }
            }
        }
    }

    fun chooseArchiveEntry(path: String) {
        val editor = state.editor ?: return
        if (editor.probing || editor.archivePath.isBlank()) return
        val candidate = editor.archiveChoices.firstOrNull { it.path == path } ?: return
        val archive = File(editor.archivePath)
        state = state.copy(editor = editor.copy(probing = true, error = null))
        scope.launch { applyArchiveCandidate(archive, candidate, editor.pickId) }
    }

    fun openEditEditor(entry: KmodEntry) {
        if (state.busy) return
        discardEditorFiles(state.editor)
        state = state.copy(
            editor = KmodEditorState(
                editing = true,
                original = entry,
                fileName = entry.file.ifBlank { kmodFileName(entry.name) },
                probe = null,
                name = entry.name,
                method = entry.method,
                command = entry.command,
                params = entry.params,
                bootStage = entry.bootStage,
                loadNow = false,
            ),
        )
    }

    suspend fun finishEditor(result: KmodOperationResult, successMessage: String) {
        state = state.copy(busy = false)
        reloadSnapshot()
        if (result.ok) {
            discardEditorFiles(state.editor)
            state = state.copy(editor = null)
            showToast(successMessage)
        } else {
            state = state.copy(
                editor = state.editor?.copy(
                    installing = false,
                    error = result.message ?: resources.getString(R.string.kmod_editor_unknown_error),
                ),
            )
        }
    }

    fun submitEditor() {
        val editor = state.editor ?: return
        if (editor.installing) return
        val name = editor.name.trim()
        if (!isSafeKmodName(name)) {
            state = state.copy(
                editor = editor.copy(error = resources.getString(R.string.kmod_editor_name_invalid)),
            )
            return
        }
        if (editor.method == KmodLoadMethod.CUSTOM && editor.command.isBlank()) {
            state = state.copy(
                editor = editor.copy(error = resources.getString(R.string.kmod_editor_command_required)),
            )
            return
        }

        if (editor.editing) {
            val original = editor.original ?: return
            val entry = original.copy(
                method = editor.method,
                command = editor.command.trim(),
                params = editor.params.trim(),
                bootStage = editor.bootStage,
            )
            state = state.copy(
                editor = editor.copy(installing = true, error = null),
                busy = true,
            )
            scope.launch {
                val result = try {
                    repository.updateModule(entry, reload = editor.loadNow)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    KmodOperationResult(false, e.message)
                }
                finishEditor(result, resources.getString(R.string.kmod_toast_updated, name))
            }
            return
        }

        val file = editor.stagedPath.takeIf { it.isNotBlank() }?.let(::File)
        if (file == null || !file.isFile) {
            state = state.copy(
                editor = editor.copy(error = resources.getString(R.string.kmod_editor_invalid_file)),
            )
            return
        }
        if (editor.probing || editor.probe == null) {
            state = state.copy(
                editor = editor.copy(error = resources.getString(R.string.kmod_editor_still_probing)),
            )
            return
        }
        val probe = editor.probe
        if (!probe.isValid) {
            state = state.copy(
                editor = editor.copy(error = resources.getString(R.string.kmod_editor_invalid_file)),
            )
            return
        }
        val info = probe.info
        val entry = KmodEntry(
            name = name,
            file = kmodFileName(name),
            vermagic = info?.vermagic.orEmpty(),
            depends = info?.depends.orEmpty(),
            softdep = info?.softdep.orEmpty(),
            method = editor.method,
            command = editor.command.trim(),
            params = editor.params.trim(),
            bootStage = editor.bootStage,
        )
        state = state.copy(
            editor = editor.copy(installing = true, error = null),
            busy = true,
        )
        scope.launch {
            val result = try {
                repository.install(KmodInstallRequest(file, entry, editor.loadNow))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                KmodOperationResult(false, e.message)
            }
            finishEditor(result, resources.getString(R.string.kmod_toast_installed, name))
        }
    }

    fun requestRemoval(name: String, managed: Boolean) {
        val snapshot = state.snapshot ?: return
        val graph = state.graph ?: return
        if (state.busy) return
        state = state.copy(
            pendingRemoval = KmodPendingRemoval(
                name = name,
                managed = managed,
                dependents = graph.dependents(name).filter { it in snapshot.loaded },
            ),
        )
    }

    fun requestSelfRemoval(name: String) {
        val snapshot = state.snapshot ?: return
        val graph = state.graph ?: return
        if (state.busy) return
        state = state.copy(
            pendingRemoval = KmodPendingRemoval(
                name = name,
                managed = false,
                dependents = graph.dependents(name).filter { it in snapshot.loaded },
                self = true,
            ),
        )
    }

    LaunchedEffect(Unit) { refresh() }

    val pickKoLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) probePickedFile(uri)
    }

    val pendingRemoval = state.pendingRemoval
    val confirmTexts = pendingRemoval?.let { removalConfirmTexts(resources, it) }
    val confirmDialog = rememberConfirmDialog(
        onConfirm = {
            val pending = state.pendingRemoval
            state = state.copy(pendingRemoval = null)
            if (pending != null) {
                runOperation(null) { repository.removeModule(pending.name, pending.managed) }
            }
        },
        onDismiss = { state = state.copy(pendingRemoval = null) },
    )
    LaunchedEffect(confirmTexts) {
        if (confirmTexts != null) {
            confirmDialog.showConfirm(
                title = confirmTexts.first,
                content = confirmTexts.second,
                markdown = true,
                confirm = resources.getString(R.string.delete),
                dismiss = resources.getString(R.string.cancel),
            )
        }
    }

    val actions = KernelModuleInstallerActions(
        onBack = { navigator.pop() },
        onRefresh = ::refresh,
        onSearchQueryChange = { query -> state = state.copy(query = query) },
        onClearSearch = { state = state.copy(query = "") },
        onToggleExpanded = { name ->
            state = state.copy(
                expanded = if (name in state.expanded) {
                    state.expanded - name
                } else {
                    state.expanded + name
                },
            )
        },
        onToggleUnmanagedSection = {
            state = state.copy(unmanagedExpanded = !state.unmanagedExpanded)
        },
        onToggleSystemUnmanaged = {
            state = state.copy(showSystemUnmanaged = !state.showSystemUnmanaged)
        },
        onToggleUnmanagedItem = { name ->
            state = state.copy(
                expandedUnmanaged = if (name in state.expandedUnmanaged) {
                    state.expandedUnmanaged - name
                } else {
                    state.expandedUnmanaged + name
                },
            )
        },
        onLoad = { name ->
            runOperation(resources.getString(R.string.kmod_toast_loaded, name)) {
                repository.loadModule(name)
            }
        },
        onUnload = { name ->
            runOperation(resources.getString(R.string.kmod_toast_unloaded, name)) {
                repository.unloadModule(name)
            }
        },
        onEdit = ::openEditEditor,
        onRemove = ::requestRemoval,
        onRemoveSelf = ::requestSelfRemoval,
        onInstall = ::openInstallEditor,
        onPickFile = { pickKoLauncher.launch(arrayOf("*/*")) },
        onSelectArchiveEntry = ::chooseArchiveEntry,
        onEditorChange = { editor -> state = state.copy(editor = editor) },
        onDismissEditor = {
            if (state.editor?.installing != true) {
                discardEditorFiles(state.editor)
                state = state.copy(editor = null)
            }
        },
        onSubmitEditor = ::submitEditor,
    )

    when (LocalUiMode.current) {
        UiMode.Miuix -> KernelModuleInstallerMiuix(state = state, actions = actions)
        UiMode.Material -> KernelModuleInstallerMaterial(state = state, actions = actions)
    }
}

private fun removalConfirmTexts(
    resources: Resources,
    pending: KmodPendingRemoval,
): Pair<String, String> {
    return if (pending.self) {
        val title = resources.getString(R.string.kmod_self_remove_title, pending.name)
        val base = resources.getString(R.string.kmod_self_remove_message, pending.name)
        val users = if (pending.dependents.isNotEmpty()) {
            resources.getString(
                R.string.kmod_remove_dependents,
                pending.dependents.joinToString(", "),
            )
        } else {
            ""
        }
        title to (base + users)
    } else if (pending.managed) {
        val title = resources.getString(R.string.kmod_remove_title, pending.name)
        val base = resources.getString(R.string.kmod_remove_message, pending.name)
        val dependents = if (pending.dependents.isNotEmpty()) {
            resources.getString(
                R.string.kmod_remove_dependents,
                pending.dependents.joinToString(", "),
            )
        } else {
            ""
        }
        title to (base + dependents)
    } else {
        val title = resources.getString(R.string.kmod_unmanaged_remove_title, pending.name)
        val base = resources.getString(R.string.kmod_unmanaged_remove_message)
        val users = if (pending.dependents.isNotEmpty()) {
            resources.getString(
                R.string.kmod_unmanaged_remove_dependents,
                pending.dependents.joinToString(", "),
            )
        } else {
            ""
        }
        title to (base + users)
    }
}

@Composable
internal fun kmodMethodLabel(method: KmodLoadMethod): String = stringResource(
    when (method) {
        KmodLoadMethod.KSUD -> R.string.kmod_method_ksud
        KmodLoadMethod.SYSTEM -> R.string.kmod_method_system
        KmodLoadMethod.CUSTOM -> R.string.kmod_method_custom
    },
)

@Composable
internal fun kmodMethodSummary(method: KmodLoadMethod): String = stringResource(
    when (method) {
        KmodLoadMethod.KSUD -> R.string.kmod_method_ksud_summary
        KmodLoadMethod.SYSTEM -> R.string.kmod_method_system_summary
        KmodLoadMethod.CUSTOM -> R.string.kmod_method_custom_summary
    },
)

@Composable
internal fun kmodBootStageLabel(stage: KmodBootStage): String = when (stage) {
    KmodBootStage.OFF -> stringResource(R.string.kmod_boot_off)
    KmodBootStage.POST_FS_DATA -> KmodBootStage.POST_FS_DATA.id
    KmodBootStage.SERVICE -> KmodBootStage.SERVICE.id
}

@Composable
internal fun kmodManagedSummary(item: KmodManagedItem): String {
    val parts = mutableListOf(
        kmodMethodLabel(item.entry.method),
        kmodBootStageLabel(item.entry.bootStage),
        formatKmodSize(item.sizeBytes),
    )
    if (item.entry.vermagic.isNotBlank()) {
        vermagicKmiOrLine(item.entry.vermagic)?.let { parts += it }
    }
    if (!item.filePresent) parts += stringResource(R.string.kmod_card_missing_file)
    return parts.joinToString(" · ")
}

@Composable
internal fun kmodSelfSummary(item: KmodSelfItem): String =
    formatKmodSize(item.module.size) + " · " +
        stringResource(R.string.kmod_unmanaged_refcount, item.module.refCount)

@Composable
internal fun kmodBlockedSourceText(source: KmodBlockedSource): String? = when (source) {
    KmodBlockedSource.SYSFS -> stringResource(
        R.string.kmod_blocked_source,
        stringResource(R.string.kmod_blocked_source_sysfs),
    )

    KmodBlockedSource.CMDLINE -> stringResource(
        R.string.kmod_blocked_source,
        stringResource(R.string.kmod_blocked_source_cmdline),
    )

    KmodBlockedSource.NONE -> null
}

@Composable
internal fun kmodProbeFailureText(failure: KoProbeFailure): String = stringResource(
    when (failure) {
        KoProbeFailure.UNREADABLE -> R.string.kmod_editor_warn_unreadable
        KoProbeFailure.EMPTY -> R.string.kmod_editor_warn_empty
        KoProbeFailure.TOO_LARGE -> R.string.kmod_editor_warn_too_large
        KoProbeFailure.NOT_ELF -> R.string.kmod_editor_warn_not_elf
        KoProbeFailure.NOT_64BIT_LE -> R.string.kmod_editor_warn_not_elf64
        KoProbeFailure.NOT_RELOCATABLE -> R.string.kmod_editor_warn_not_relocatable
        KoProbeFailure.UNSUPPORTED_ARCH -> R.string.kmod_editor_warn_arch
    },
)

/**
 * GKI kernels compare the module's KMI when it records one; modules without
 * the android tag fall back to the kernel line (a 6.1 module on android14-6.1).
 * Pre-5.10 vendor kernels have no KMI, so no warning is shown.
 */
@Composable
internal fun kmodProbeKmiWarning(probe: KoProbeResult, kernelRelease: String): String? {
    val vermagic = probe.info?.vermagic?.takeIf { it.isNotBlank() } ?: return null
    if (kernelRelease.isBlank()) return null
    if (vermagicMatchesKernel(vermagic, kernelRelease)) return null
    if (!parseKernelVersion(kernelRelease).isGKI()) return null
    val deviceKmi = vermagicKmi(kernelRelease) ?: return null
    val moduleKmi = vermagicKmi(vermagic)
    if (moduleKmi != null) {
        if (moduleKmi == deviceKmi) return null
        return stringResource(R.string.kmod_editor_warn_kmi, moduleKmi, deviceKmi)
    }
    val moduleLine = vermagicKernelLine(vermagic) ?: return null
    if (moduleLine == deviceKmi.substringAfter('-')) return null
    return stringResource(R.string.kmod_editor_warn_kmi_line, moduleLine, deviceKmi)
}
