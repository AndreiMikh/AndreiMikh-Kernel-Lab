package com.sukisu.nova.ui.kernelFlash

import android.net.Uri
import com.sukisu.nova.ui.kernelFlash.state.HorizonKernelState

object KernelFlashStateHolder {
    var currentState: HorizonKernelState? = null
    var currentUri: Uri? = null
    var currentSlot: String? = null
    var currentKpmPatchEnabled: Boolean = false
    var currentKpmUndoPatch: Boolean = false
    var currentKpmModuleEnabled: Boolean = false
    var currentKpmModuleUri: Uri? = null

    fun clear() {
        currentState = null
        currentUri = null
        currentSlot = null
        currentKpmPatchEnabled = false
        currentKpmUndoPatch = false
        currentKpmModuleEnabled = false
        currentKpmModuleUri = null
    }
}
