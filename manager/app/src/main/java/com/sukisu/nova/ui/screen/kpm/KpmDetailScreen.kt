package com.sukisu.nova.ui.screen.kpm

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.sukisu.nova.ui.LocalUiMode
import com.sukisu.nova.ui.UiMode
import com.sukisu.nova.ui.navigation3.Navigator
import com.sukisu.nova.ui.viewmodel.KpmDetailViewModel

@Composable
fun KpmDetailScreen(navigator: Navigator, moduleId: String) {
    val viewModel = viewModel<KpmDetailViewModel>(key = moduleId)
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    LaunchedEffect(moduleId) { viewModel.bind(moduleId) }
    LaunchedEffect(state.finished) {
        if (state.finished) navigator.pop()
    }
    when (LocalUiMode.current) {
        UiMode.Miuix -> KpmDetailMiuix(navigator, viewModel, state)
        UiMode.Material -> KpmDetailMaterial(navigator, viewModel, state)
    }
}
