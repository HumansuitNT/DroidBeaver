package com.droidbeaver.app

import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import com.droidbeaver.app.ui.components.hyperPointerTracker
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
import androidx.core.view.WindowInsetsControllerCompat
import androidx.fragment.app.FragmentActivity
import com.droidbeaver.app.model.ThemeMode
import com.droidbeaver.app.ui.L10n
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

            val darkTheme = when (state.settings.themeMode) {
                ThemeMode.DARK -> true
                ThemeMode.LIGHT -> false
                ThemeMode.SYSTEM -> isSystemInDarkTheme()
            }

            val secureWindow = state.settings.screenProtection || state.isAppLocked

            LaunchedEffect(secureWindow) {
                if (secureWindow) {
                    window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
                } else {
                    window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
                }
            }

            LaunchedEffect(darkTheme) {
                val controller = WindowInsetsControllerCompat(window, window.decorView)
                controller.isAppearanceLightStatusBars = !darkTheme
                controller.isAppearanceLightNavigationBars = !darkTheme
            }

            LaunchedEffect(state.settings.highRefreshRate) {
                applyRefreshRateMode(state.settings.highRefreshRate)
            }

            DroidBeaverTheme(
                themeMode = state.settings.themeMode,
                accentPreset = state.settings.accentPreset,
                language = state.settings.language
            ) {
                val str = L10n

                val screenRoute = when {
                    state.isAppLocked -> 0
                    state.showSettingsScreen -> 3
                    state.activeConnection == null -> 1
                    else -> 2
                }

                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .hyperPointerTracker()
                ) {
                    AnimatedContent(
                        targetState = screenRoute,
                        transitionSpec = {
                            val isForward = targetState > initialState
                            if (isForward) {
                                (fadeIn(tween(210, easing = FastOutSlowInEasing)) +
                                    scaleIn(
                                        initialScale = 0.94f,
                                        animationSpec = tween(230, easing = FastOutSlowInEasing)
                                    ) +
                                    slideInVertically(tween(230, easing = FastOutSlowInEasing)) { it / 28 })
                                    .togetherWith(
                                        fadeOut(tween(150)) +
                                            scaleOut(
                                                targetScale = 0.97f,
                                                animationSpec = tween(180, easing = FastOutSlowInEasing)
                                            )
                                    )
                            } else {
                                (fadeIn(tween(200, easing = FastOutSlowInEasing)) +
                                    scaleIn(
                                        initialScale = 0.97f,
                                        animationSpec = tween(210, easing = FastOutSlowInEasing)
                                    ))
                                    .togetherWith(
                                        fadeOut(tween(170, easing = FastOutSlowInEasing)) +
                                            scaleOut(
                                                targetScale = 0.94f,
                                                animationSpec = tween(200, easing = FastOutSlowInEasing)
                                            ) +
                                            slideOutVertically(tween(200, easing = FastOutSlowInEasing)) { it / 28 }
                                    )
                            }
                        },
                        label = "rootScreenTransition"
                    ) { route ->
                        when (route) {
                            0 -> LockScreen(
                                expectedPin = state.settings.pinCode,
                                onUnlocked = { vm.unlockApp() }
                            )
                            3 -> SettingsScreen(
                                state = state,
                                viewModel = vm,
                                onClose = { vm.closeSettings() }
                            )
                            1 -> ConnectionsScreen(state = state, viewModel = vm)
                            else -> WorkspaceScreen(state = state, viewModel = vm)
                        }
                    }
                }

                // Android Keystore key reset warning
                if (state.vaultKeyResetWarning) {
                    AlertDialog(
                        onDismissRequest = { vm.dismissVaultKeyResetWarning() },
                        containerColor = IdeColors.Surface,
                        title = {
                            Text(
                                text = str.vaultResetTitle,
                                color = IdeColors.Warning,
                                fontWeight = FontWeight.Bold,
                                fontSize = 16.sp
                            )
                        },
                        text = {
                            Text(
                                text = str.vaultResetMessage,
                                color = IdeColors.OnSurface,
                                fontSize = 13.sp
                            )
                        },
                        confirmButton = {
                            Button(onClick = { vm.dismissVaultKeyResetWarning() }) {
                                Text(str.vaultResetAcknowledge)
                            }
                        }
                    )
                }

                // 1-Tap GitHub Release Auto-Update Dialog (gated by flavor BuildConfig.SELF_UPDATE_ENABLED)
                if (BuildConfig.SELF_UPDATE_ENABLED) {
                    state.availableUpdate?.let { update ->
                        val progress = state.updateDownloadProgress
                        AlertDialog(
                            onDismissRequest = { if (progress == null) vm.dismissUpdate() },
                            containerColor = IdeColors.Surface,
                            title = {
                                Text(
                                    text = "${str.updateAvailablePrefix} ${update.tagName}",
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
                                        Text("${str.downloadingApk}: $progress%", color = IdeColors.Success, fontSize = 12.sp)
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
                                    Text(if (progress != null) str.downloading else str.updateOneTap)
                                }
                            },
                            dismissButton = {
                                if (progress == null) {
                                    TextButton(onClick = { vm.dismissUpdate() }) { Text(str.later) }
                                }
                            }
                        )
                    }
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
