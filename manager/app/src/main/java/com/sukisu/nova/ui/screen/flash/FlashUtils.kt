package com.sukisu.nova.ui.screen.flash

import android.net.Uri
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.Parcelable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Adb
import androidx.compose.material.icons.rounded.DeleteForever
import androidx.compose.material.icons.rounded.RemoveModerator
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.parcelize.Parcelize
import com.sukisu.nova.R
import com.sukisu.nova.data.repository.isAutoDeleteModuleZipEnabled
import com.sukisu.nova.ui.util.FlashResult
import com.sukisu.nova.ui.util.LkmSelection
import com.sukisu.nova.ui.util.downloadBoot
import com.sukisu.nova.ksuApp
import com.sukisu.nova.ui.navigation3.deleteExternalZipCache
import com.sukisu.nova.ui.util.flashModule
import com.sukisu.nova.ui.util.installBoot
import com.sukisu.nova.ui.util.installKpmKernelModule
import com.sukisu.nova.ui.util.removeKpmKernelModule
import com.sukisu.nova.ui.util.patchKpmBoot
import com.sukisu.nova.ui.util.restoreBoot
import com.sukisu.nova.ui.util.uninstallPermanently
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.time.Duration.Companion.milliseconds

enum class FlashingStatus {
    FLASHING,
    SUCCESS,
    FAILED
}

enum class UninstallType(val icon: ImageVector, val title: Int, val message: Int) {
    TEMPORARY(
        Icons.Rounded.RemoveModerator,
        R.string.settings_uninstall_temporary,
        R.string.settings_uninstall_temporary_message
    ),
    PERMANENT(
        Icons.Rounded.DeleteForever,
        R.string.settings_uninstall_permanent,
        R.string.settings_uninstall_permanent_message
    ),
    RESTORE_STOCK_IMAGE(
        Icons.Rounded.RestartAlt,
        R.string.settings_restore_stock_image,
        R.string.settings_restore_stock_image_message
    ),
    NONE(Icons.Rounded.Adb, 0, 0)
}

@Parcelize
sealed class FlashIt : Parcelable {
    @Parcelize
    data class FlashBoot(
        val boot: Uri? = null,
        val lkm: LkmSelection,
        val ota: Boolean,
        val partition: String? = null,
        val allowShell: Boolean = false,
        val enableAdb: Boolean = false,
        val backup: Boolean = false,
        val blockModules: String = "",
        val spoofRelease: String = "",
        val spoofVersion: String = "",
        val kpmEnabled: Boolean = false,
        val kpmUndo: Boolean = false,
        val kpmBoot: Uri? = null,
    ) : FlashIt()

    @Parcelize
    data class DownloadBoot(
        val url: String,
        val partition: String,
        val lkm: LkmSelection,
        val allowShell: Boolean = false,
        val enableAdb: Boolean = false,
        val backup: Boolean = false,
        val blockModules: String = "",
        val spoofRelease: String = "",
        val spoofVersion: String = "",
        val kpmEnabled: Boolean = false,
        val kpmUndo: Boolean = false,
        val kpmBoot: Uri? = null,
    ) : FlashIt()

    @Parcelize
    data class PatchKpmBoot(val boot: Uri? = null, val undo: Boolean = false) : FlashIt()

    @Parcelize
    data class InstallKpmModule(
        val module: Uri? = null,
        val persist: Boolean = true,
    ) : FlashIt()

    @Parcelize
    data object RemoveKpmModule : FlashIt()

    @Parcelize
    data class FlashModules(
        val uris: List<Uri>,
        val fromExternalIntent: Boolean = false,
    ) : FlashIt()

    /** Runs [steps] in order and stops at the first failure. */
    @Parcelize
    data class Sequence(val steps: List<FlashIt>) : FlashIt()

    @Parcelize
    data object FlashRestore : FlashIt()

    @Parcelize
    data object FlashUninstall : FlashIt()
}

fun flashModulesSequentially(
    uris: List<Uri>,
    onStdout: (String) -> Unit,
    onStderr: (String) -> Unit,
    deleteInstalledZips: Boolean = false,
): FlashResult {
    var needsReboot = false
    try {
        for (uri in uris) {
            flashModule(uri, onStdout, onStderr, deleteSourceOnSuccess = deleteInstalledZips).apply {
                needsReboot = needsReboot || showReboot
                if (code != 0) {
                    return FlashResult(code, err, needsReboot)
                }
            }
        }
        return FlashResult(0, "", needsReboot)
    } finally {
        uris.forEach { deleteExternalZipCache(ksuApp, it) }
    }
}

fun flashIt(
    flashIt: FlashIt,
    onStdout: (String) -> Unit,
    onStderr: (String) -> Unit
): FlashResult {
    return when (flashIt) {
        is FlashIt.FlashBoot -> installBoot(
            flashIt.boot,
            flashIt.lkm,
            flashIt.ota,
            flashIt.partition,
            flashIt.allowShell,
            flashIt.enableAdb,
            flashIt.backup,
            flashIt.blockModules,
            flashIt.spoofRelease,
            flashIt.spoofVersion,
            onStdout,
            onStderr,
            kpmEnabled = flashIt.kpmEnabled,
            kpmUndo = flashIt.kpmUndo,
            kpmBoot = flashIt.kpmBoot,
        )

        is FlashIt.DownloadBoot -> downloadBoot(
            flashIt.url,
            flashIt.partition,
            flashIt.lkm,
            flashIt.allowShell,
            flashIt.enableAdb,
            flashIt.backup,
            flashIt.blockModules,
            flashIt.spoofRelease,
            flashIt.spoofVersion,
            onStdout,
            onStderr,
            kpmEnabled = flashIt.kpmEnabled,
            kpmUndo = flashIt.kpmUndo,
            kpmBoot = flashIt.kpmBoot,
        )

        is FlashIt.FlashModules -> {
            flashModulesSequentially(
                uris = flashIt.uris,
                onStdout = onStdout,
                onStderr = onStderr,
                deleteInstalledZips = isAutoDeleteModuleZipEnabled() && !flashIt.fromExternalIntent,
            )
        }

        is FlashIt.PatchKpmBoot -> patchKpmBoot(flashIt.boot, onStdout, onStderr, undo = flashIt.undo)
        is FlashIt.InstallKpmModule ->
            installKpmKernelModule(flashIt.module, flashIt.persist, onStdout, onStderr)
        is FlashIt.Sequence -> {
            var needsReboot = false
            for (step in flashIt.steps) {
                val result = flashIt(step, onStdout, onStderr)
                needsReboot = needsReboot || result.showReboot
                if (result.code != 0) {
                    return FlashResult(result.code, result.err, needsReboot, result.outputFile)
                }
            }
            FlashResult(0, "", needsReboot)
        }
        FlashIt.RemoveKpmModule -> removeKpmKernelModule(onStdout, onStderr)
        FlashIt.FlashRestore -> restoreBoot(onStdout, onStderr)
        FlashIt.FlashUninstall -> uninstallPermanently(onStdout, onStderr)
    }
}

@Composable
fun FlashEffect(
    flashIt: FlashIt,
    text: String,
    logContent: StringBuilder,
    onTextUpdate: (String) -> Unit,
    onShowRebootChange: (Boolean) -> Unit,
    onFlashingStatusChange: (FlashingStatus) -> Unit,
    enabled: Boolean = true,
    hasStarted: Boolean = false,
    onFlashStarted: () -> Unit = {},
) {
    LaunchedEffect(enabled) {
        if (!enabled || hasStarted || text.isNotEmpty()) {
            return@LaunchedEffect
        }
        onFlashStarted()
        var currentText = text
        val mainHandler = Handler(Looper.getMainLooper())
        withContext(Dispatchers.IO) {
            flashIt(flashIt, onStdout = {
                val tempText = "$it\n"
                if (tempText.startsWith("[H[J")) { // clear command
                    currentText = tempText.substring(6)
                } else {
                    currentText += tempText
                }
                mainHandler.post {
                    onTextUpdate(currentText)
                }
                synchronized(logContent) {
                    logContent.append(it).append("\n")
                }
            }, onStderr = {
                synchronized(logContent) {
                    logContent.append(it).append("\n")
                }
            }).apply {
                if (code != 0) {
                    currentText += "Error code: $code.\n $err Please save and check the log.\n"
                    mainHandler.post {
                        onTextUpdate(currentText)
                    }
                }
                if (showReboot) {
                    currentText += "\n\n\n"
                    mainHandler.post {
                        onTextUpdate(currentText)
                        onShowRebootChange(true)
                    }
                }
                mainHandler.post {
                    onFlashingStatusChange(if (code == 0) FlashingStatus.SUCCESS else FlashingStatus.FAILED)
                }
            }
        }
    }
}

fun saveLog(
    logContent: StringBuilder,
    scope: CoroutineScope,
    fallbackText: String = "",
    showMessage: (String) -> Unit
): () -> Unit {
    return {
        scope.launch {
            val content = synchronized(logContent) {
                if (logContent.isNotEmpty()) logContent.toString() else fallbackText
            }
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val format = SimpleDateFormat("yyyy-MM-dd-HH-mm-ss", Locale.getDefault())
                    val date = format.format(Date())
                    val dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
                    dir.mkdirs()
                    val file = File(dir, "SukiSU_Nova_install_log_${date}.log")
                    file.writeText(content)
                    file.absolutePath
                }
            }
            result.fold(
                onSuccess = { path -> showMessage("Log saved to $path") },
                onFailure = { e -> showMessage("Failed to save log: ${e.message ?: e.javaClass.simpleName}") }
            )
        }
    }
}

private const val JAILBREAK_WARNING_COUNTDOWN = 10

@Composable
internal fun rememberJailbreakWarningCountdown(show: Boolean): Int {
    var countdown by remember { mutableIntStateOf(JAILBREAK_WARNING_COUNTDOWN) }
    LaunchedEffect(show) {
        if (show) {
            countdown = JAILBREAK_WARNING_COUNTDOWN
            while (countdown > 0) {
                delay(1000.milliseconds)
                countdown--
            }
        }
    }
    return countdown
}

@Composable
fun JailbreakFlashWarningDialog(
    onConfirm: () -> Unit,
    onDismiss: () -> Unit
) {
    val countdown = rememberJailbreakWarningCountdown(show = true)

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(android.R.string.dialog_alert_title)) },
        text = {
            Text(
                stringResource(R.string.jailbreak_flash_warning),
                style = MaterialTheme.typography.bodyMedium
            )
        },
        confirmButton = {
            TextButton(
                onClick = onConfirm,
                enabled = countdown == 0
            ) {
                Text(
                    if (countdown > 0)
                        stringResource(R.string.jailbreak_flash_warning_countdown, countdown)
                    else
                        stringResource(R.string.install_next)
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(android.R.string.cancel))
            }
        }
    )
}
