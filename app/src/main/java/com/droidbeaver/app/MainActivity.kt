package com.droidbeaver.app

import android.os.Build
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.fragment.app.FragmentActivity
import com.droidbeaver.app.ui.MainViewModel
import com.droidbeaver.app.ui.screens.ConnectionsScreen
import com.droidbeaver.app.ui.screens.LockScreen
import com.droidbeaver.app.ui.screens.SettingsScreen
import com.droidbeaver.app.ui.screens.WorkspaceScreen
import com.droidbeaver.app.ui.theme.DroidBeaverTheme
import com.droidbeaver.app.ui.theme.IdeColors

class MainActivity : FragmentActivity() {

    private val vm: MainViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val state by vm.uiState.collectAsState()

            LaunchedEffect(state.settings.highRefreshRate) {
                applyRefreshRateMode(state.settings.highRefreshRate)
            }

            DroidBeaverTheme(
                themeMode = state.settings.themeMode,
                accentPreset = state.settings.accentPreset,
                language = state.settings.language
            ) {
                when {
                    state.isAppLocked -> LockScreen(
                        expectedPin = state.settings.pinCode,
                        onUnlocked = { vm.unlockApp() }
                    )
                    state.showSettingsScreen -> SettingsScreen(
                        state = state,
                        viewModel = vm,
                        onClose = { vm.closeSettings() }
                    )
                    state.activeConnection == null -> ConnectionsScreen(state = state, viewModel = vm)
                    else -> WorkspaceScreen(state = state, viewModel = vm)
                }

                // 1-Tap GitHub Release Auto-Update Dialog
                state.availableUpdate?.let { update ->
                    val progress = state.updateDownloadProgress
                    AlertDialog(
                        onDismissRequest = { if (progress == null) vm.dismissUpdate() },
                        containerColor = IdeColors.Surface,
                        title = {
                            Text(
                                text = "Доступно обновление ${update.tagName}",
                                fontWeight = FontWeight.Bold,
                                fontSize = 16.sp
                            )
                        },
                        text = {
                            Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                                Text(
                                    text = update.releaseName,
                                    color = IdeColors.Primary,
                                    fontWeight = FontWeight.SemiBold,
                                    fontSize = 13.sp
                                )
                                if (update.body.isNotBlank()) {
                                    Spacer(Modifier.height(8.dp))
                                    Text(
                                        text = update.body.take(500),
                                        color = IdeColors.OnSurface,
                                        fontSize = 12.sp
                                    )
                                }
                                if (progress != null) {
                                    Spacer(Modifier.height(12.dp))
                                    Text("Загрузка APK: $progress%", color = IdeColors.Success, fontSize = 12.sp)
                                    Spacer(Modifier.height(4.dp))
                                    LinearProgressIndicator(
                                        progress = { progress / 100f },
                                        modifier = Modifier.fillMaxWidth(),
                                        color = IdeColors.Primary
                                    )
                                }
                            }
                        },
                        confirmButton = {
                            Button(
                                enabled = progress == null,
                                onClick = { vm.installAvailableUpdate() }
                            ) {
                                Text(if (progress != null) "Загрузка..." else "Обновить в 1 клик")
                            }
                        },
                        dismissButton = {
                            if (progress == null) {
                                TextButton(onClick = { vm.dismissUpdate() }) { Text("Позже") }
                            }
                        }
                    )
                }
            }
        }
    }

    override fun onStop() {
        super.onStop()
        vm.onAppBackgrounded()
    }

    override fun onStart() {
        super.onStart()
        vm.onAppResumed()
    }

    private fun applyRefreshRateMode(highRefreshRate: Boolean) {
        runCatching {
            val currentDisplay = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                display
            } else {
                @Suppress("DEPRECATION")
                windowManager.defaultDisplay
            } ?: return
            val targetMode = if (highRefreshRate) {
                currentDisplay.supportedModes.maxByOrNull { it.refreshRate }
            } else {
                currentDisplay.supportedModes.minByOrNull { kotlin.math.abs(it.refreshRate - 60f) }
            } ?: return
            val params = window.attributes
            if (params.preferredDisplayModeId != targetMode.modeId) {
                params.preferredDisplayModeId = targetMode.modeId
                window.attributes = params
            }
        }
    }
}
