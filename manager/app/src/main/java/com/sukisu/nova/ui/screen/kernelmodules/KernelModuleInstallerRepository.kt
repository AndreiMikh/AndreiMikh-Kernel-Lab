@file:Suppress("RETURN_VALUE_NOT_USED")

package com.sukisu.nova.ui.screen.kernelmodules

import com.sukisu.nova.ui.util.getKsuDaemonPath
import com.sukisu.nova.ui.util.getRootShell
import com.sukisu.nova.ui.util.probeKoModule
import com.sukisu.nova.ui.util.shellQuote
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

@androidx.compose.runtime.Immutable
internal data class KmodInstallRequest(
    val file: File,
    val entry: KmodEntry,
    val loadNow: Boolean,
)

@androidx.compose.runtime.Immutable
internal data class KmodOperationResult(
    val ok: Boolean,
    val message: String? = null,
    val rebootRequired: Boolean = false,
)

/**
 * Thin root-side client for `ksud kmod`. ksud owns the manifest, dependency
 * ordering, loading, unloading and boot-time loading; this class only stages a
 * picked file and translates the JSON ksud prints.
 */
internal class KernelModuleInstallerRepository {
    private val mutex = Mutex()
    private var cachedKsudPath: String? = null

    suspend fun snapshot(): KmodSnapshot = mutex.withLock {
        val ksud = resolveKsud() ?: error("ksud is unavailable")
        val outcome = runKsud(ksud, listOf("kmod", "list"))
        if (!outcome.isSuccess) {
            error(outcome.errorText().ifBlank { "Cannot read kernel module state" })
        }
        val response = decodeKmodList(outcome.out.joinToString("\n"))
            ?: error("ksud returned an invalid kernel module list")
        response.toSnapshot(ksud)
    }

    suspend fun install(request: KmodInstallRequest): KmodOperationResult = mutex.withLock {
        withContext(Dispatchers.IO) {
            val ksud = resolveKsud()
                ?: return@withContext KmodOperationResult(false, "ksud is unavailable")
            val name = request.entry.name
            if (!isSafeKmodName(name)) {
                return@withContext KmodOperationResult(false, "Invalid module name: $name")
            }
            val staging = "$KMOD_DIR/.incoming-$name-${System.currentTimeMillis()}.ko"
            try {
                val probe = probeKoModule(request.file)
                if (!probe.isValid) {
                    return@withContext KmodOperationResult(
                        false,
                        "The selected file is not a usable kernel module (${probe.failure?.name})",
                    )
                }

                val staged = runShell(
                    buildString {
                        appendLine("set -e")
                        appendLine("mkdir -p ${KMOD_DIR.shellQuote()}")
                        appendLine(
                            "cat ${request.file.absolutePath.shellQuote()} > " +
                                staging.shellQuote(),
                        )
                        appendLine("chmod 600 ${staging.shellQuote()}")
                    },
                )
                if (!staged.isSuccess) {
                    return@withContext KmodOperationResult(false, staged.errorText())
                }

                val args = buildList {
                    add("kmod")
                    add("install")
                    add(staging)
                    add("--name")
                    add(name)
                    add("--method")
                    add(request.entry.method.id)
                    if (request.entry.command.isNotBlank()) {
                        add("--command")
                        add(request.entry.command)
                    }
                    if (request.entry.params.isNotBlank()) {
                        add("--params")
                        add(request.entry.params)
                    }
                    add("--boot-stage")
                    add(request.entry.bootStage.id)
                    if (request.loadNow) add("--load")
                }
                runKsudOperation(ksud, args)
            } catch (e: Exception) {
                KmodOperationResult(false, e.message ?: "Failed to install the kernel module")
            } finally {
                runCatching { runShell("rm -f ${staging.shellQuote()}") }
            }
        }
    }

    suspend fun updateModule(entry: KmodEntry, reload: Boolean): KmodOperationResult =
        mutex.withLock {
            withContext(Dispatchers.IO) {
                val ksud = resolveKsud()
                    ?: return@withContext KmodOperationResult(false, "ksud is unavailable")
                val args = buildList {
                    add("kmod")
                    add("update")
                    add(entry.name)
                    add("--method")
                    add(entry.method.id)
                    add("--command")
                    add(entry.command.trim())
                    add("--params")
                    add(entry.params.trim())
                    add("--boot-stage")
                    add(entry.bootStage.id)
                    if (reload) add("--load")
                }
                runKsudOperation(ksud, args)
            }
        }

    suspend fun loadModule(name: String): KmodOperationResult = mutex.withLock {
        withContext(Dispatchers.IO) {
            val ksud = resolveKsud()
                ?: return@withContext KmodOperationResult(false, "ksud is unavailable")
            runKsudOperation(ksud, listOf("kmod", "load", name))
        }
    }

    suspend fun unloadModule(name: String): KmodOperationResult = mutex.withLock {
        withContext(Dispatchers.IO) {
            val ksud = resolveKsud()
                ?: return@withContext KmodOperationResult(false, "ksud is unavailable")
            runKsudOperation(ksud, listOf("kmod", "unload", name))
        }
    }

    /**
     * Managed modules are removed through `ksud kmod remove` (unload dependents,
     * delete files and manifest entry). Unmanaged modules are only unloaded;
     * the page never deletes files it does not own.
     */
    suspend fun removeModule(name: String, managed: Boolean): KmodOperationResult = mutex.withLock {
        withContext(Dispatchers.IO) {
            val ksud = resolveKsud()
                ?: return@withContext KmodOperationResult(false, "ksud is unavailable")
            val command = if (managed) "remove" else "unload"
            runKsudOperation(ksud, listOf("kmod", command, name))
        }
    }

    private suspend fun runKsudOperation(
        ksud: String,
        args: List<String>,
    ): KmodOperationResult {
        val outcome = runKsud(ksud, args)
        val parsed = decodeKmodCommandOutcome(outcome.out.joinToString("\n"))
        if (parsed != null) {
            return KmodOperationResult(parsed.ok, parsed.message, parsed.rebootRequired)
        }
        if (!outcome.isSuccess) {
            return KmodOperationResult(false, outcome.errorText())
        }
        return KmodOperationResult(true)
    }

    private suspend fun runKsud(ksud: String, args: List<String>): ShellOutcome {
        val command = (listOf(ksud) + args).joinToString(" ") { it.shellQuote() }
        return runShell(command)
    }

    /**
     * Prefer the installed daemon (stable across manager updates); fall back to
     * the manager's bundled libksud.so when it is missing.
     */
    private suspend fun resolveKsud(): String? {
        cachedKsudPath?.let { path -> return path }
        val installed = "/data/adb/ksud"
        val hasInstalled = runShell(
            "test -x ${installed.shellQuote()} && echo yes || true",
        ).out.any { it.trim() == "yes" }
        val path = if (hasInstalled) {
            installed
        } else {
            runCatching { getKsuDaemonPath() }
                .getOrNull()
                ?.takeIf { File(it).isFile }
        }
        cachedKsudPath = path
        return path
    }
}

private class ShellOutcome(
    val code: Int,
    val out: List<String>,
    val err: List<String>,
) {
    val isSuccess: Boolean get() = code == 0

    fun errorText(): String =
        err.joinToString("\n").ifBlank { out.joinToString("\n") }.ifBlank { "exit $code" }
}

private suspend fun runShell(script: String): ShellOutcome = withContext(Dispatchers.IO) {
    val out = ArrayList<String>()
    val err = ArrayList<String>()
    val result = getRootShell().newJob().add(script).to(out, err).exec()
    ShellOutcome(result.code, out.toList(), err.toList())
}
