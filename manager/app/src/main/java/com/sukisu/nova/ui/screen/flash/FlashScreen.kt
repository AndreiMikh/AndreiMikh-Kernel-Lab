package com.sukisu.nova.ui.screen.flash

import android.widget.Toast
import androidx.activity.compose.LocalActivity
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.dropUnlessResumed
import androidx.navigationevent.NavigationEventInfo
import androidx.navigationevent.compose.NavigationBackHandler
import androidx.navigationevent.compose.rememberNavigationEventState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.sukisu.nova.Natives
import com.sukisu.nova.R
import com.sukisu.nova.data.repository.isSoftRebootPreferred
import com.sukisu.nova.ui.LocalUiMode
import com.sukisu.nova.ui.UiMode
import com.sukisu.nova.ui.navigation3.LocalNavigator
import com.sukisu.nova.ui.util.reboot
import kotlinx.coroutines.delay
import kotlin.time.Duration.Companion.milliseconds

/** Whether this operation (or a chained sequence) writes the boot image. */
private fun FlashIt.containsFlashBoot(): Boolean = when (this) {
    is FlashIt.FlashBoot -> true
    is FlashIt.Sequence -> steps.any { it.containsFlashBoot() }
    else -> false
}

@Composable
fun FlashScreen(
    flashIt: FlashIt,
    onBackEnabledChange: (Boolean) -> Unit,
    onModuleFlashFinished: () -> Unit,
) {
    val navigator = LocalNavigator.current
    val context = LocalContext.current
    val activity = LocalActivity.current
    val scope = rememberCoroutineScope()
    var text by rememberSaveable { mutableStateOf("") }
    val logContent = remember { StringBuilder() }
    var showRebootAction by rememberSaveable { mutableStateOf(false) }
    var flashingStatus by rememberSaveable { mutableStateOf(FlashingStatus.FLASHING) }
    var actionInProgress by rememberSaveable { mutableStateOf(false) }
    var autoCloseCancelled by rememberSaveable { mutableStateOf(false) }
    var hasStartedFlashing by rememberSaveable { mutableStateOf(false) }
    val needJailbreakWarning =
        Natives.isLateLoadMode && flashIt.containsFlashBoot()
    // Soft reboot keeps the jailbreak and still applies modules
    val softReboot = flashIt is FlashIt.FlashModules && isSoftRebootPreferred()
    var flashingEnabled by rememberSaveable { mutableStateOf(!needJailbreakWarning) }
    var warningDismissed by remember { mutableStateOf(false) }
    val uiMode = LocalUiMode.current
    val snackbarHost = remember { SnackbarHostState() }
    val backEnabled = flashingStatus != FlashingStatus.FLASHING

    fun isWarningPending() = needJailbreakWarning && !flashingEnabled && !warningDismissed

    SideEffect { onBackEnabledChange(backEnabled) }
    NavigationBackHandler(
        state = rememberNavigationEventState(NavigationEventInfo.None),
        isBackEnabled = !backEnabled,
        onBackCompleted = {},
    )

    fun showMessage(message: String) {
        scope.launch {
            if (uiMode == UiMode.Material) {
                snackbarHost.showSnackbar(message)
            } else {
                Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
            }
        }
    }

    FlashEffect(
        flashIt = flashIt,
        text = text,
        logContent = logContent,
        onTextUpdate = { text = it },
        onShowRebootChange = { showRebootAction = it },
        onFlashingStatusChange = { status ->
            flashingStatus = status
            if (flashIt is FlashIt.FlashModules) onModuleFlashFinished()
        },
        enabled = flashingEnabled,
        hasStarted = hasStartedFlashing,
        onFlashStarted = { hasStartedFlashing = true },
    )

    LaunchedEffect(flashingStatus, flashIt, autoCloseCancelled) {
        if (
            flashingStatus == FlashingStatus.SUCCESS &&
            !autoCloseCancelled &&
            flashIt is FlashIt.FlashModules &&
            flashIt.uris.size > 1
        ) {
            delay(2500.milliseconds)
            if (!autoCloseCancelled && !actionInProgress) {
                if (flashIt.fromExternalIntent) {
                    activity?.finish()
                } else {
                    navigator.pop()
                }
            }
        }
    }

    val state = FlashUiState(
        text = text,
        showRebootAction = showRebootAction,
        flashingStatus = flashingStatus,
        showJailbreakWarning = isWarningPending(),
        rebootLabelRes = if (softReboot) R.string.reboot_soft else R.string.reboot,
        actionInProgress = actionInProgress,
    )
    val saveLogAction = saveLog(logContent, scope, fallbackText = text) { showMessage(it) }
    val actions = FlashScreenActions(
        onBack = dropUnlessResumed { if (backEnabled) navigator.pop() },
        onSaveLog = {
            if (flashingStatus == FlashingStatus.SUCCESS) {
                autoCloseCancelled = true
            }
            saveLogAction()
        },
        onReboot = {
            autoCloseCancelled = true
            actionInProgress = true
            scope.launch {
                withContext(Dispatchers.IO) {
                    reboot(if (softReboot) "soft_reboot" else "")
                }
            }
        },
        onClose = dropUnlessResumed { navigator.pop() },
        onConfirmJailbreakWarning = { if (isWarningPending()) flashingEnabled = true },
        onDismissJailbreakWarning = dropUnlessResumed {
            if (isWarningPending()) {
                warningDismissed = true
                navigator.pop()
            }
        },
        onUserInteraction = {
            if (flashingStatus == FlashingStatus.SUCCESS) {
                autoCloseCancelled = true
            }
        },
    )

    when (LocalUiMode.current) {
        UiMode.Miuix -> FlashScreenMiuix(state, actions)
        UiMode.Material -> FlashScreenMaterial(state, actions, snackbarHost)
    }
}
