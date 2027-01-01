package com.sukisu.nova.ui.viewmodel

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import android.os.SystemClock
import android.system.Os
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.sukisu.nova.BuildConfig
import com.sukisu.nova.ui.screen.extensions.VersionSpoofProbe
import com.sukisu.nova.ui.screen.extensions.VersionSpoofRepository
import com.sukisu.nova.Natives
import com.sukisu.nova.R
import com.sukisu.nova.data.repository.CiManagerUpdater
import com.sukisu.nova.data.repository.SettingsRepository
import com.sukisu.nova.data.repository.SettingsRepositoryImpl
import com.sukisu.nova.data.repository.KEY_CUSTOM_HOME_TITLE
import com.sukisu.nova.data.repository.KEY_HIDE_HOME_CARD_DECORATION
import com.sukisu.nova.data.repository.KEY_HIDE_HOME_CARD_STATUS_TEXT
import com.sukisu.nova.data.repository.KEY_HOME_CARD_STICKERS
import com.sukisu.nova.data.repository.KEY_DYNAMIC_HOME_CARD_FIT
import com.sukisu.nova.data.repository.KEY_DYNAMIC_WALLPAPER_FPS
import com.sukisu.nova.data.repository.KEY_DYNAMIC_WALLPAPER_SPEED
import com.sukisu.nova.data.repository.KEY_DYNAMIC_HOME_CARD_OFFSET_X
import com.sukisu.nova.data.repository.KEY_DYNAMIC_HOME_CARD_OFFSET_Y
import com.sukisu.nova.data.repository.KEY_DYNAMIC_HOME_CARD_PATH
import com.sukisu.nova.data.repository.KEY_DYNAMIC_HOME_CARD_UPDATED_AT
import com.sukisu.nova.data.repository.KEY_DYNAMIC_HOME_CARD_ZOOM
import com.sukisu.nova.data.repository.KEY_HOME_CARD_IMAGE_PATH
import com.sukisu.nova.data.repository.KEY_HOME_CARD_IMAGE_STYLE
import com.sukisu.nova.data.repository.KEY_HOME_LAYOUT
import com.sukisu.nova.data.repository.KEY_HOME_STATUS_ALIGNMENT
import com.sukisu.nova.data.repository.KEY_HOME_STATUS_SCALE
import com.sukisu.nova.data.repository.KEY_HOME_PILL_SCALE
import com.sukisu.nova.data.repository.KEY_HOME_STATUS_WIDTH_FRACTION
import com.sukisu.nova.data.repository.KEY_SHOW_HOME_CARD_IMAGE_WITHOUT_BACKGROUND
import java.io.File
import com.sukisu.nova.getKernelVersion
import com.sukisu.nova.ksuApp
import com.sukisu.nova.ui.screen.home.HomeLoadState
import com.sukisu.nova.ui.screen.home.HomeUiState
import com.sukisu.nova.ui.screen.home.SystemInfo
import com.sukisu.nova.ui.screen.home.UpdateProgress
import com.sukisu.nova.ui.screen.home.UpdateStage
import com.sukisu.nova.ui.screen.home.getHomeModuleCount
import com.sukisu.nova.ui.screen.home.getManagerVersion
import com.sukisu.nova.ui.component.background.DynamicWallpaperFit
import com.sukisu.nova.ui.component.background.DynamicWallpaperTransform
import com.sukisu.nova.ui.util.checkNewCiVersion
import com.sukisu.nova.ui.screen.home.formatZygiskImplementation
import com.sukisu.nova.ui.util.checkNewVersion
import com.sukisu.nova.ui.util.getKpmModuleCount
import com.sukisu.nova.ui.util.getKpmVersion
import com.sukisu.nova.ui.util.getSuperuserCount
import com.sukisu.nova.ui.util.getSELinuxStatusRaw
import com.sukisu.nova.ui.util.getZygiskImplementationInfo
import com.sukisu.nova.ui.util.HomeCardSticker
import com.sukisu.nova.ui.util.HomeCardImageStyle
import com.sukisu.nova.ui.util.ImageStorage
import com.sukisu.nova.ui.util.HomeLayout
import com.sukisu.nova.ui.util.HomeStatusAlignment
import com.sukisu.nova.ui.util.HomeStatusStyle
import com.sukisu.nova.ui.util.listModules
import com.sukisu.nova.ui.util.module.LatestVersionInfo
import com.sukisu.nova.ui.util.resolveDeviceName
import com.sukisu.nova.ui.util.rootAvailable

class HomeViewModel(
    private val settingsRepo: SettingsRepository = SettingsRepositoryImpl()
) : ViewModel() {

    private companion object {
        const val UPDATE_CHECK_INTERVAL_MILLIS = 60 * 60 * 1_000L
        const val UPDATE_RETRY_INTERVAL_MILLIS = 5 * 60 * 1_000L
    }

    private val settingsPrefs = ksuApp.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val settingsListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == null || key == KEY_CUSTOM_HOME_TITLE) {
            updateContent { it.copy(customHomeTitle = settingsRepo.customHomeTitle) }
        }
        if (key == null || key == KEY_HOME_CARD_IMAGE_PATH) {
            updateContent { it.copy(homeCardImagePath = existingHomeCardImage()) }
        }
        if (
            key == null || key == KEY_DYNAMIC_HOME_CARD_PATH ||
            key == KEY_DYNAMIC_HOME_CARD_UPDATED_AT
        ) {
            updateContent {
                it.copy(
                    dynamicHomeCardPath = existingDynamicHomeCard(),
                    dynamicHomeCardUpdatedAt = settingsRepo.dynamicHomeCardUpdatedAt,
                )
            }
        }
        if (key == null || key == KEY_DYNAMIC_HOME_CARD_FIT || key == KEY_DYNAMIC_HOME_CARD_ZOOM ||
            key == KEY_DYNAMIC_HOME_CARD_OFFSET_X || key == KEY_DYNAMIC_HOME_CARD_OFFSET_Y
        ) {
            updateContent { it.copy(dynamicHomeCardTransform = dynamicHomeCardTransform()) }
        }
        if (key == null || key == KEY_DYNAMIC_WALLPAPER_FPS || key == KEY_DYNAMIC_WALLPAPER_SPEED) {
            updateContent {
                it.copy(
                    dynamicPlaybackFps = settingsRepo.dynamicWallpaperFps,
                    dynamicPlaybackSpeed = settingsRepo.dynamicWallpaperSpeed,
                )
            }
        }
        if (key == null || key == KEY_HIDE_HOME_CARD_STATUS_TEXT) {
            updateContent { it.copy(hideHomeCardStatusText = settingsRepo.hideHomeCardStatusText) }
        }
        if (key == null || key == KEY_HIDE_HOME_CARD_DECORATION) {
            updateContent { it.copy(hideHomeCardDecoration = settingsRepo.hideHomeCardDecoration) }
        }
        if (key == null || key == KEY_HOME_CARD_STICKERS) {
            updateContent { it.copy(homeCardStickers = existingHomeCardStickers()) }
        }
        if (key == null || key == KEY_HOME_LAYOUT) {
            updateContent { it.copy(homeLayout = HomeLayout.fromValue(settingsRepo.homeLayout)) }
        }
        if (key == null || key == KEY_HOME_STATUS_ALIGNMENT) {
            updateContent {
                it.copy(
                    homeStatusAlignment = HomeStatusAlignment.fromValue(
                        settingsRepo.homeStatusAlignment
                    )
                )
            }
        }
        if (key == null || key == KEY_HOME_STATUS_SCALE) {
            updateContent {
                it.copy(homeStatusScale = HomeStatusStyle.coerceScale(settingsRepo.homeStatusScale))
            }
        }
        if (key == null || key == KEY_HOME_PILL_SCALE) {
            updateContent {
                it.copy(homePillScale = HomeStatusStyle.coercePillScale(settingsRepo.homePillScale))
            }
        }
        if (key == null || key == KEY_HOME_STATUS_WIDTH_FRACTION) {
            updateContent {
                it.copy(
                    homeStatusWidthFraction = HomeStatusStyle.coerceWidth(
                        settingsRepo.homeStatusWidthFraction
                    )
                )
            }
        }
        if (key == null || key == KEY_HOME_CARD_IMAGE_STYLE) {
            updateContent {
                it.copy(homeCardImageStyle = HomeCardImageStyle.fromValue(settingsRepo.homeCardImageStyle))
            }
        }
        if (key == null || key == KEY_SHOW_HOME_CARD_IMAGE_WITHOUT_BACKGROUND) {
            updateContent {
                it.copy(showHomeCardImageWithoutBackground = settingsRepo.showHomeCardImageWithoutBackground)
            }
        }
        if (key == null || key == "show_ai_home_card") {
            updateContent { it.copy(showAiHomeCard = settingsRepo.showAiHomeCard) }
        }
    }

    
    private fun existingHomeCardImage(): String =
        settingsRepo.homeCardImagePath.takeIf { it.isNotEmpty() && File(it).isFile } ?: ""

    private fun existingDynamicHomeCard(): String =
        ImageStorage.dynamicHomeCardFile(ksuApp)?.absolutePath.orEmpty()

    private fun dynamicHomeCardTransform(): DynamicWallpaperTransform = DynamicWallpaperTransform(
        fit = DynamicWallpaperFit.fromValue(settingsRepo.dynamicHomeCardFit),
        zoom = settingsRepo.dynamicHomeCardZoom,
        offsetX = settingsRepo.dynamicHomeCardOffsetX,
        offsetY = settingsRepo.dynamicHomeCardOffsetY,
    ).sanitized()

    private fun existingHomeCardStickers(): List<HomeCardSticker> =
        settingsRepo.homeCardStickers.filter { File(it.path).isFile }

    private val _uiState = MutableStateFlow(HomeLoadState())
    val uiState: StateFlow<HomeLoadState> = _uiState.asStateFlow()
    private var refreshJob: Job? = null
    private var refreshPending = false
    private var hasResumed = false
    private var updateCheckInProgress = false
    private var nextUpdateCheckAt = 0L

    init {
        settingsPrefs.registerOnSharedPreferenceChangeListener(settingsListener)
        refresh()
    }

    override fun onCleared() {
        settingsPrefs.unregisterOnSharedPreferenceChangeListener(settingsListener)
    }

    fun onResume(isCurrentPage: Boolean) {
        // Match the probe's lifetime, not saved UI state restored after process death.
        if (hasResumed && isCurrentPage) {
            // Returning from the system installer without updating means the user
            // cancelled; drop the "confirm installation" card so prompts can retry.
            if (_uiState.value.content?.updateProgress?.stage == UpdateStage.AWAITING_USER) {
                updateContent { it.copy(updateProgress = null) }
            }
            refresh()
        }
        hasResumed = true
    }

    fun refresh() {
        // Main-thread callers share one probe; a resume during it requests one trailing refresh.
        if (refreshJob?.isActive == true) {
            refreshPending = true
            return
        }
        refreshJob = viewModelScope.launch {
            do {
                refreshPending = false
                _uiState.update { it.copy(isRefreshing = true, error = null) }
                try {
                    val baseState = withContext(Dispatchers.IO) { buildState() }
                    _uiState.update { current ->
                        current.copy(
                            content = baseState.copy(
                                ciUpdateBusy = current.content?.ciUpdateBusy ?: false,
                                updateProgress = current.content?.updateProgress,
                                // Keep the last known update info while the throttled check runs.
                                latestVersionInfo = current.content?.latestVersionInfo
                                    ?: baseState.latestVersionInfo,
                                ciLatestVersionInfo = current.content?.ciLatestVersionInfo
                                    ?: baseState.ciLatestVersionInfo,
                            ),
                            isRefreshing = false,
                        )
                    }
                    if (baseState.checkUpdateEnabled && !updateCheckInProgress &&
                        SystemClock.elapsedRealtime() >= nextUpdateCheckAt
                    ) {
                        updateCheckInProgress = true
                        try {
                            val latestVersionInfo = withContext(Dispatchers.IO) { checkNewVersion() }
                            val interval = if (latestVersionInfo.versionCode > 0) {
                                updateContent { it.copy(latestVersionInfo = latestVersionInfo) }
                                UPDATE_CHECK_INTERVAL_MILLIS
                            } else {
                                // Transient failures stay retryable without hammering the source.
                                UPDATE_RETRY_INTERVAL_MILLIS
                            }
                            nextUpdateCheckAt = SystemClock.elapsedRealtime() + interval
                        } finally {
                            updateCheckInProgress = false
                        }
                    }
                    if (baseState.checkCiUpdateEnabled) {
                        val ciVersionInfo = withContext(Dispatchers.IO) { checkNewCiVersion() }
                        updateContent { it.copy(ciLatestVersionInfo = ciVersionInfo) }
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    _uiState.update {
                        it.copy(isRefreshing = false, error = error.message ?: error.javaClass.simpleName)
                    }
                }
                currentCoroutineContext().ensureActive()
            } while (refreshPending)
        }
    }

    private fun updateContent(transform: (HomeUiState) -> HomeUiState) {
        _uiState.update { current ->
            current.content?.let { current.copy(content = transform(it)) } ?: current
        }
    }

    fun installCiUpdate() = installUpdate(isCi = true)

    fun installReleaseUpdate() = installUpdate(isCi = false)

    private fun installUpdate(isCi: Boolean) {
        val content = _uiState.value.content ?: return
        val info = if (isCi) content.ciLatestVersionInfo else content.latestVersionInfo
        if (info.versionCode <= content.currentManagerVersionCode || info.downloadUrl.isBlank()) return
        if (!settingsRepo.checkUpdate || (isCi && !settingsRepo.checkCiUpdate)) return
        if (content.updateProgress?.isBlocking == true) return
        updateContent {
            it.copy(
                ciUpdateBusy = true,
                updateProgress = UpdateProgress(isCi = isCi, stage = UpdateStage.DOWNLOADING),
            )
        }
        viewModelScope.launch {
            try {
                val installed = withContext(Dispatchers.IO) {
                    CiManagerUpdater(ksuApp).updateAndInstall(
                        info,
                        keepApk = !settingsRepo.autoDeleteUpdateApk,
                        onStage = { stage ->
                            val uiStage = when (stage) {
                                CiManagerUpdater.Stage.DOWNLOADING -> UpdateStage.DOWNLOADING
                                CiManagerUpdater.Stage.VERIFYING -> UpdateStage.VERIFYING
                                CiManagerUpdater.Stage.INSTALLING -> UpdateStage.INSTALLING
                            }
                            updateProgress { it.copy(stage = uiStage) }
                        },
                        onProgress = { downloadedBytes, totalBytes, bytesPerSecond ->
                            updateProgress {
                                it.copy(
                                    stage = UpdateStage.DOWNLOADING,
                                    downloadedBytes = downloadedBytes,
                                    totalBytes = totalBytes,
                                    bytesPerSecond = bytesPerSecond,
                                )
                            }
                        },
                    )
                }
                updateProgress {
                    it.copy(
                        stage = if (installed) UpdateStage.COMPLETED else UpdateStage.AWAITING_USER,
                        bytesPerSecond = 0L,
                    )
                }
                val message = if (installed) R.string.ci_update_install_success
                    else R.string.ci_update_install_submitted
                android.widget.Toast.makeText(ksuApp, message, android.widget.Toast.LENGTH_LONG).show()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                updateProgress {
                    it.copy(
                        stage = UpdateStage.FAILED,
                        bytesPerSecond = 0L,
                        error = e.message ?: ksuApp.getString(R.string.ci_update_download_failed),
                    )
                }
                android.widget.Toast.makeText(ksuApp, e.message ?: ksuApp.getString(R.string.ci_update_download_failed), android.widget.Toast.LENGTH_LONG).show()
            } finally {
                updateContent { it.copy(ciUpdateBusy = false) }
            }
        }
    }

    private fun updateProgress(transform: (UpdateProgress) -> UpdateProgress) {
        updateContent { state ->
            state.updateProgress?.let { state.copy(updateProgress = transform(it)) } ?: state
        }
    }

    private fun loadCounts(preview: Boolean, modulesJson: String?): Triple<Int?, Int?, Int?> {
        // The allowlist and KPM live in the kernel; there is nothing to count without one.
        val superuserCount = if (preview) null else runCatching { getSuperuserCount() }.getOrNull()
        val moduleCount = modulesJson?.let(::getHomeModuleCount)
        // KPM may be served by the boot image's kpimg or by a separately loaded
        // kpm.ko, so it can exist on LKM kernels too; probe the host instead of
        // assuming built-in and hide the tile when no host answers.
        val kpmCount = if (preview) null else runCatching {
            val version = getKpmVersion()
            if (version.isEmpty() ||
                version.contains("Error", ignoreCase = true) ||
                version.contains("unsupported", ignoreCase = true)
            ) {
                null
            } else {
                getKpmModuleCount()
            }
        }.getOrNull()
        return Triple(superuserCount, moduleCount, kpmCount)
    }

    private suspend fun buildState(): HomeUiState {
        val kernelVersion = getKernelVersion()
        val isManager = Natives.isManager
        val ksuVersion = if (isManager) Natives.version else null
        val kernelUAPIVersion = if (isManager) Natives.kernelUAPIVersion else null
        val managerUAPIVersion = Natives.managerUAPIVersion
        val lkmMode = ksuVersion?.let { if (kernelVersion.isGKI()) Natives.isLkmMode else null }
        val isRootAvailable = rootAvailable()
        val managerVersion = getManagerVersion(ksuApp)
        val kernelFullVersion = if (isManager) Natives.getFullVersion() else null
        val isPreviewMode = !isManager && isRootAvailable

        currentCoroutineContext().ensureActive()
        // Only the module count comes from the module list now.
        val modulesJson = if (isRootAvailable) runCatching { listModules() }.getOrNull() else null
        currentCoroutineContext().ensureActive()
        val counts = if (isRootAvailable) {
            loadCounts(isPreviewMode, modulesJson)
        } else {
            Triple(null, null, null)
        }
        currentCoroutineContext().ensureActive()
        val zygiskImplementation = if (isManager && isRootAvailable) {
            formatZygiskImplementation(
                info = getZygiskImplementationInfo(),
                notInstalledText = ksuApp.getString(R.string.home_zygisk_not_installed),
                disabledText = ksuApp.getString(R.string.home_zygisk_disabled),
                rebootRequiredText = ksuApp.getString(R.string.home_zygisk_reboot_required),
            )
        } else null

        val versionSpoofProbe = if (isManager && isRootAvailable) {
            VersionSpoofRepository.probeWarning()
        } else {
            VersionSpoofProbe(supported = false, warningHidden = false, isSpoofed = false)
        }

        return HomeUiState(
            hideVersionMismatchWarning = versionSpoofProbe.warningHidden,
            isVersionSpoofSupported = versionSpoofProbe.supported,
            isVersionSpoofed = versionSpoofProbe.isSpoofed,
            kernelVersion = kernelVersion,
            ksuVersion = ksuVersion,
            lkmMode = lkmMode,
            isLkmBundled = lkmMode == true && Natives.isLkmBundled,
            isManager = isManager,
            isManagerPrBuild = BuildConfig.IS_PR_BUILD,
            isKernelPrBuild = Natives.isPrBuild,
            requiresNewKernel = isManager && Natives.managerUAPIVersion > Natives.kernelUAPIVersion,
            requiresNewManager = isManager && Natives.managerUAPIVersion < Natives.kernelUAPIVersion,
            kernelUAPIVersion = kernelUAPIVersion,
            managerUAPIVersion = managerUAPIVersion,
            isRootAvailable = isRootAvailable,
            isPreviewMode = isPreviewMode,
            superuserCount = counts.first,
            moduleCount = counts.second,
            kpmCount = counts.third,
            isSafeMode = Natives.isSafeMode,
            isLateLoadMode = Natives.isLateLoadMode,
            checkUpdateEnabled = settingsRepo.checkUpdate,
            checkCiUpdateEnabled = settingsRepo.checkUpdate && settingsRepo.checkCiUpdate,
            customHomeTitle = settingsRepo.customHomeTitle,
            homeCardImagePath = existingHomeCardImage(),
            dynamicHomeCardPath = existingDynamicHomeCard(),
            dynamicHomeCardUpdatedAt = settingsRepo.dynamicHomeCardUpdatedAt,
            dynamicHomeCardTransform = dynamicHomeCardTransform(),
            dynamicPlaybackFps = settingsRepo.dynamicWallpaperFps,
            dynamicPlaybackSpeed = settingsRepo.dynamicWallpaperSpeed,
            hideHomeCardStatusText = settingsRepo.hideHomeCardStatusText,
            hideHomeCardDecoration = settingsRepo.hideHomeCardDecoration,
            homeCardStickers = existingHomeCardStickers(),
            homeLayout = HomeLayout.fromValue(settingsRepo.homeLayout),
            homeStatusAlignment = HomeStatusAlignment.fromValue(settingsRepo.homeStatusAlignment),
            homeStatusScale = HomeStatusStyle.coerceScale(settingsRepo.homeStatusScale),
            homePillScale = HomeStatusStyle.coercePillScale(settingsRepo.homePillScale),
            homeStatusWidthFraction = HomeStatusStyle.coerceWidth(settingsRepo.homeStatusWidthFraction),
            homeCardImageStyle = HomeCardImageStyle.fromValue(settingsRepo.homeCardImageStyle),
            showHomeCardImageWithoutBackground = settingsRepo.showHomeCardImageWithoutBackground,
            showAiHomeCard = settingsRepo.showAiHomeCard,
            showFullStatus = ksuApp.getSharedPreferences("settings", Context.MODE_PRIVATE)
                .getBoolean("show_fingerprint", true),
            hideHomeWarnings = ksuApp.getSharedPreferences("settings", Context.MODE_PRIVATE)
                .getBoolean("hide_home_warnings", false),
            latestVersionInfo = LatestVersionInfo(),
            currentManagerVersionCode = managerVersion.versionCode,
            systemInfo = SystemInfo(
                kernelVersion = Os.uname().release,
                managerVersion = "${managerVersion.versionName} (${managerVersion.versionCode}-${managerUAPIVersion})",
                deviceModel = resolveDeviceName(),
                kernelFullVersion = kernelFullVersion,
                fingerprint = Build.FINGERPRINT,
                selinuxStatus = getSELinuxStatusRaw(),
                seccompStatus = runCatching {
                    Os.prctl(21 /* PR_GET_SECCOMP */, 0, 0, 0, 0)
                }.getOrDefault(-1),
                zygiskImplementation = zygiskImplementation,
            ),
        )
    }
}
