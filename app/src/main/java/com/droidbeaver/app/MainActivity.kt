package com.droidbeaver.app

import android.os.Build
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.viewmodel.compose.viewModel
import com.droidbeaver.app.ui.MainViewModel
import com.droidbeaver.app.ui.screens.ConnectionsScreen
import com.droidbeaver.app.ui.screens.LockScreen
import com.droidbeaver.app.ui.screens.WorkspaceScreen
import com.droidbeaver.app.ui.theme.DroidBeaverTheme

class MainActivity : FragmentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableHighRefreshRate()
        enableEdgeToEdge()
        setContent {
            val vm: MainViewModel = viewModel()
            val state by vm.uiState.collectAsState()
            DroidBeaverTheme(darkTheme = state.settings.darkTheme) {
                when {
                    state.isAppLocked -> LockScreen(
                        expectedPin = state.settings.pinCode,
                        onUnlocked = { vm.unlockApp() }
                    )
                    state.activeConnection == null -> ConnectionsScreen(state = state, viewModel = vm)
                    else -> WorkspaceScreen(state = state, viewModel = vm)
                }
            }
        }
    }

    private fun enableHighRefreshRate() {
        runCatching {
            val currentDisplay = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                display
            } else {
                @Suppress("DEPRECATION")
                windowManager.defaultDisplay
            } ?: return
            val bestMode = currentDisplay.supportedModes.maxByOrNull { it.refreshRate } ?: return
            val params = window.attributes
            if (params.preferredDisplayModeId != bestMode.modeId) {
                params.preferredDisplayModeId = bestMode.modeId
                window.attributes = params
            }
        }
    }
}
