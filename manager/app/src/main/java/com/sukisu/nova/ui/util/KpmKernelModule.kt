@file:Suppress("RETURN_VALUE_NOT_USED")

package com.sukisu.nova.ui.util

import android.net.Uri
import com.sukisu.nova.getKernelRelease
import com.sukisu.nova.ksuApp
import com.topjohnwu.superuser.CallbackList
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

private const val KPM_DIR = "/data/adb/kpm"
private const val LEGACY_KPM_BOOT_SCRIPT = "/data/adb/post-fs-data.d/kpm-host.sh"
private val KMI_PATTERN = Regex("""android\d+-\d+(?:\.\d+)*(?:-kg\d+)?""")

/**
 * Persisted host name used when the kernel has no GKI KMI to name it after.
 * ksud's boot stage probes the same file, so both sides must agree.
 */
private const val KPM_CUSTOM_MODULE = "kpm-custom.ko"

/**
 * Where the loader records the module name the `.ko` actually registered.
 *
 * The name inside the ELF has nothing to do with the file name, and
 * implementations disagree on it, so nothing here assumes one: the loader diffs
 * /sys/module around the insmod and stores whatever appeared.
 */
private const val HOST_NAME_FILE = "$KPM_DIR/host.name"

/**
 * Install/load the KPM host as a standalone kernel module (`ksud insmod`).
 *
 * `persist = true` writes the `.ko` to /data/adb/kpm; on the next boot ksud's
 * own post-fs-data path loads `kpm-<kmi>.ko` (or `kpm-custom.ko` when the
 * kernel has no GKI KMI) before the userspace `.kpm` modules.  `persist = false`
 * is a one-boot test load: the temporary file is removed after the module has
 * been loaded.
 *
 * This path never touches the boot image.
 */
fun installKpmKernelModule(
    customModule: Uri?,
    persist: Boolean,
    onStdout: (String) -> Unit,
    onStderr: (String) -> Unit,
    /** false stages the module for the next boot instead of insmod-ing it now. */
    loadNow: Boolean = true,
): FlashResult {
    if (!rootAvailable()) {
        onStderr("Root is required to load a kernel module")
        return FlashResult(1, "Root is required to load a kernel module", false)
    }

    fun read(cmd: String): String = withNewRootShell {
        val stdout = ArrayList<String>()
        val stderr = ArrayList<String>()
        val result = newJob().add(cmd).to(stdout, stderr).exec()
        if (!result.isSuccess) {
            error(stderr.joinToString("\n").ifBlank {
                stdout.joinToString("\n").ifBlank { "exit ${result.code}" }
            })
        }
        stdout.joinToString("\n").trim()
    }

    fun run(cmd: String): ShellResult {
        val stdoutLines = ArrayList<String>()
        val out = object : CallbackList<String?>() {
            override fun onAddElement(s: String?) {
                s?.let {
                    stdoutLines.add(it)
                    onStdout(it)
                }
            }
        }
        val err = object : CallbackList<String?>() {
            override fun onAddElement(s: String?) { s?.let(onStderr) }
        }
        return withNewRootShell {
            val result = newJob().add(cmd).to(out, err).exec()
            ShellResult(
                code = result.code,
                err = result.err.joinToString("\n"),
                out = stdoutLines.joinToString("\n"),
            )
        }
    }

    fun moduleNames(): Set<String> = read("ls /sys/module")
        .lineSequence()
        .map { it.trim() }
        .filter { it.isNotEmpty() }
        .toSet()

    /** Whether a KPM host answers right now, whatever its module is called. */
    fun hostActive(ksud: String): Boolean =
        runCatching { read("$ksud kpm version") }.getOrDefault("").isNotBlank()

    var cached: File? = null
    var remotePath: String? = null
    var keep = false
    try {
        val appKsud = getKsuDaemonPath()
        val installedKsud = "/data/adb/ksud"
        val ksud = if (read("test -x ${installedKsud.shellQuote()} && echo yes || true") == "yes") {
            installedKsud
        } else {
            onStdout("- /data/adb/ksud is missing; using the manager's bundled libksud")
            appKsud
        }
        val kmi = runCatching { read("$ksud boot-info current-kmi") }
            .getOrNull()
            ?.trim()
            ?.takeIf { KMI_PATTERN.matches(it) }
        // Non-GKI kernels (vendor 4.x/5.4 trees) have no androidN KMI.  Only
        // the bundled module and the persisted file name depend on it; a .ko
        // built against the running kernel still loads and test-loads.
        if (kmi == null) {
            onStdout("- No GKI KMI on this kernel; a bundled kpm.ko cannot be used")
        }

        val loaded = hostActive(ksud)
        if (!persist && loaded) {
            onStdout("- kpm is already loaded; test load skipped")
            keep = true
            return FlashResult(0, "", false)
        }

        val fileName = when {
            // Staged for a kernel that is not running yet (AnyKernel3): its KMI
            // may differ, so use the generic name ksud probes at boot.
            persist && !loadNow -> KPM_CUSTOM_MODULE
            persist && kmi != null -> "kpm-$kmi.ko"
            persist -> KPM_CUSTOM_MODULE
            kmi != null -> "kpm-test-$kmi.ko"
            else -> "kpm-test-custom.ko"
        }
        remotePath = "$KPM_DIR/$fileName"
        cached = File(ksuApp.cacheDir, "kpm-host-${System.currentTimeMillis()}.ko")
        if (customModule != null) {
            onStdout("- Reading selected kpm.ko")
            ksuApp.contentResolver.openInputStream(customModule)?.use { input ->
                cached.outputStream().use { output -> input.copyTo(output) }
            } ?: error("Cannot open the selected .ko")
        } else {
            val kmiName = kmi ?: error(
                "No bundled kpm.ko for this kernel; select a matching .ko file"
            )
            val asset = "kpm/modules/kpm-$kmiName.ko"
            onStdout("- Using bundled module: $asset")
            try {
                ksuApp.assets.open(asset).use { input ->
                    cached.outputStream().use { output -> input.copyTo(output) }
                }
            } catch (e: Exception) {
                error("No bundled kpm.ko for KMI $kmiName; select a matching .ko file")
            }
        }

        validateKpmElf(cached)
        readKoVermagic(cached)?.let { vermagic ->
            onStdout("- Module built for kernel: $vermagic")
            val running = getKernelRelease()
            // Bundled modules use a generic vermagic on purpose; only a custom
            // module is expected to match this device's kernel.
            if (customModule != null && !vermagicMatchesKernel(vermagic, running)) {
                onStdout("- Note: running kernel is $running; installing anyway, ksud retries with its vermagic")
            }
        }
        onStdout("- Staging kpm.ko as $remotePath")
        run(
            "mkdir -p ${KPM_DIR.shellQuote()} && " +
                "cat ${cached.absolutePath.shellQuote()} > ${remotePath.shellQuote()} && " +
                "chmod 600 ${remotePath.shellQuote()}"
        ).let { result ->
            if (result.code != 0) {
                error("Cannot stage kpm.ko: ${result.errorText()}")
            }
        }

        if (persist) {
            onStdout("- Staged for ksud native auto-load on the next boot")
        }

        if (loaded) {
            onStdout("- kpm is already loaded; skipped ksud insmod")
        } else if (loadNow) {
            onStdout("- Loading kpm.ko with ksud insmod")
            val before = moduleNames()
            val loadedNow = run("$ksud insmod ${remotePath.shellQuote()}")
            // The name lives in the ELF, not in the file name, so take whatever
            // appeared in /sys/module instead of requiring one specific name.
            val appeared = moduleNames() - before
            if (appeared.isNotEmpty()) {
                if (appeared.size > 1) {
                    onStdout("- Modules that appeared while loading: ${appeared.joinToString(", ")}")
                }
                val hostName = appeared.first()
                run("printf '%s' ${hostName.shellQuote()} > ${HOST_NAME_FILE.shellQuote()}")
                onStdout("- Loaded host module: $hostName")
            } else if (loadedNow.code == 0) {
                onStdout("- Module is loaded, but /sys/module shows no new entry")
            } else if (hostActive(ksud)) {
                // A host loaded by an older build answers KPM already, so the
                // "already exists" failure is harmless.
                onStdout("- A host already answers KPM; the insmod error is harmless")
            } else {
                error("ksud insmod failed: ${loadedNow.errorText()}")
            }
        } else {
            onStdout("- Staged; ksud loads it on the next boot")
        }

        if (persist) {
            // Migrate devices that still carry the old post-fs-data.d hook only
            // after the new .ko is staged and, when needed, loaded successfully.
            run("rm -f ${LEGACY_KPM_BOOT_SCRIPT.shellQuote()} 2>/dev/null || true")
            onStdout("- ksud will auto-load $remotePath on the next boot")
        }

        if (!persist) {
            run("rm -f ${remotePath.shellQuote()} 2>/dev/null || true")
            remotePath = null
        }
        onStdout(
            when {
                !persist -> "- KPM kernel module test-loaded; it will disappear after reboot"
                !loadNow -> "- KPM kernel module staged; it will be loaded on the next boot"
                else -> "- KPM kernel module installed and loaded"
            }
        )
        keep = true
        return FlashResult(0, "", false)
    } catch (e: Exception) {
        val message = e.message ?: "Failed to load the KPM kernel module"
        onStderr(message)
        return FlashResult(1, message, false)
    } finally {
        cached?.delete()
        if (!keep) {
            remotePath?.let {
                runCatching { run("rm -f ${it.shellQuote()} 2>/dev/null || true") }
            }
        }
    }
}

/**
 * Force-remove persisted KPM host/module files, then try to unload the live host.
 * File deletion always runs first and does not depend on whether a KPM module is
 * loaded; `.kpm` files are deleted even when a live unload fails, so they cannot
 * come back on the next boot. The current boot may keep them until reboot.
 */
fun removeKpmKernelModule(
    onStdout: (String) -> Unit,
    onStderr: (String) -> Unit,
): FlashResult {
    if (!rootAvailable()) {
        onStderr("Root is required to remove the KPM kernel module")
        return FlashResult(1, "Root is required to remove the KPM kernel module", false)
    }

    fun read(cmd: String): String = withNewRootShell {
        val stdout = ArrayList<String>()
        val stderr = ArrayList<String>()
        val result = newJob().add(cmd).to(stdout, stderr).exec()
        if (!result.isSuccess) {
            error(stderr.joinToString("\n").ifBlank {
                stdout.joinToString("\n").ifBlank { "exit ${result.code}" }
            })
        }
        stdout.joinToString("\n").trim()
    }

    fun run(cmd: String): ShellResult {
        val stdoutLines = ArrayList<String>()
        val out = object : CallbackList<String?>() {
            override fun onAddElement(s: String?) {
                s?.let {
                    stdoutLines.add(it)
                    onStdout(it)
                }
            }
        }
        val err = object : CallbackList<String?>() {
            override fun onAddElement(s: String?) { s?.let(onStderr) }
        }
        return withNewRootShell {
            val result = newJob().add(cmd).to(out, err).exec()
            ShellResult(result.code, result.err.joinToString("\n"), stdoutLines.joinToString("\n"))
        }
    }

    return try {
        // Remove the boot copies first. This must happen even when no KPM
        // module is loaded, and even if ksud cannot be resolved below.
        onStdout("- Removing the persisted KPM files")
        val cleanup = run(
            "rm -f -- ${KPM_DIR}/kpm-*.ko ${KPM_DIR}/*.kpm " +
                LEGACY_KPM_BOOT_SCRIPT.shellQuote()
        )
        if (cleanup.code != 0) {
            error("Cannot remove the persisted KPM files: ${cleanup.errorText()}")
        }

        val installedKsud = "/data/adb/ksud"
        val ksud = when {
            read("test -x ${installedKsud.shellQuote()} && echo yes || true") == "yes" -> installedKsud
            else -> runCatching { getKsuDaemonPath() }.getOrNull()
        }
        if (ksud == null) {
            onStderr("- ksud is unavailable; cannot unload live KPM modules")
        } else {
            val modules = runCatching { read("$ksud kpm list") }
                .getOrDefault("")
                .lineSequence()
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .toList()
            for (name in modules) {
                val result = run("$ksud kpm unload ${name.shellQuote()}")
                val stillListed = run("$ksud kpm list").out
                    .lineSequence()
                    .any { it.trim() == name }
                if (result.code != 0 || stillListed) {
                    onStderr("- Could not unload KPM module $name: ${result.errorText()}")
                }
            }
        }

        // The recorded name is whatever the .ko registered; nothing assumes a
        // fixed name. A device that never recorded one keeps the host until the
        // next reboot.
        val recorded = read("cat ${HOST_NAME_FILE.shellQuote()} 2>/dev/null || true").trim()
        onStdout("- Unloading the kpm host with rmmod")
        if (recorded.isEmpty()) {
            onStdout("- No recorded host module name; reboot to unload it")
        } else {
            run("/system/bin/rmmod ${recorded.shellQuote()} 2>/dev/null || true")
        }
        val stillLoaded = recorded.isNotEmpty() &&
            read("test -d /sys/module/${recorded.shellQuote()} && echo loaded || true") == "loaded"
        if (stillLoaded) {
            error(
                "KPM boot files were removed, but the host module is still loaded because " +
                    "dependent KPM modules are busy. Reboot to finish removing it."
            )
        }
        // Keep the record only while the host is still resident: it is what a
        // later removal needs to rmmod the right module.
        run("rm -f ${HOST_NAME_FILE.shellQuote()} 2>/dev/null || true")
        onStdout("- KPM kernel module unloaded; persisted KPM files removed")
        FlashResult(0, "", false)
    } catch (e: Exception) {
        val message = e.message ?: "Failed to remove the KPM kernel module"
        onStderr(message)
        FlashResult(1, message, false)
    }
}

private data class ShellResult(val code: Int, val err: String, val out: String) {
    fun errorText(): String = err.ifBlank { out }.ifBlank { "exit $code" }
}

private fun validateKpmElf(file: File) {
    check(file.isFile && file.length() >= 1024) { "Selected .ko is empty" }
    // InputStream.readNBytes is Android 13 (API 33) and later; manager supports
    // API 24, so read the fixed-size header manually.
    val header = ByteArray(64)
    val read = file.inputStream().use { stream ->
        var offset = 0
        while (offset < header.size) {
            val count = stream.read(header, offset, header.size - offset)
            if (count < 0) break
            offset += count
        }
        offset
    }
    check(read == header.size) { "Selected .ko is truncated" }
    check(
        header[0] == 0x7f.toByte() && header[1] == 'E'.code.toByte() &&
            header[2] == 'L'.code.toByte() && header[3] == 'F'.code.toByte()
    ) { "Selected file is not an ELF .ko" }
    check(header[4] == 2.toByte()) { "Selected .ko is not 64-bit" }
    check(header[5] == 1.toByte()) { "Selected .ko is not little-endian" }
    val buffer = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
    check(buffer.getShort(16).toInt() == 1) { "Selected ELF is not a relocatable kernel module" }
    check(buffer.getShort(18).toInt() == 0xB7) { "Selected .ko is not AArch64" }
}
