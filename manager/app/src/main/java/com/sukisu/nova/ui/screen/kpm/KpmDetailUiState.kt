package com.sukisu.nova.ui.screen.kpm

import androidx.compose.runtime.Immutable
import com.sukisu.nova.data.model.KpmModule

@Immutable
data class KpmDetailUiState(
    val moduleId: String = "",
    val module: KpmModule? = null,
    val configText: String = "",
    val originalConfig: String = "",
    val configExists: Boolean = false,
    val configSupported: Boolean = false,
    val isLoading: Boolean = true,
    val isBusy: Boolean = false,
    val error: String? = null,
    val message: String? = null,
    val finished: Boolean = false,
) {
    val configSize: Int get() = configText.toByteArray().size
    val configDirty: Boolean get() = configText != originalConfig
}
