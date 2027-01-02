package com.droidbeaver.app

import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.BackEventCompat
import androidx.activity.compose.PredictiveBackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.RoundedCornerShape
import com.droidbeaver.app.ui.components.LiquidFlowOverlayHost
import com.droidbeaver.app.ui.components.LocalLiquidFlowController
import com.droidbeaver.app.ui.components.LocalScreenProtection
import com.droidbeaver.app.ui.components.hyperPointerTracker
import com.droidbeaver.app.ui.components.secureDialogProperties
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowInsetsControllerCompat
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.ProcessLifecycleOwner
import com.droidbeaver.app.model.ThemeMode
import com.droidbeaver.app.ui.WorkspaceTab
import kotlinx.coroutines.CancellationException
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

    private val processLifecycleObserver = LifecycleEventObserver { _, event ->
        when (event) {
            Lifecycle.Event.ON_STOP -> {
                vm.onAppBackgrounded()
                if (vm.uiState.value.settings.lockEnabled) {
                    window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
                }
            }
            Lifecycle.Event.ON_START -> {
                vm.onAppForegrounded()
                if (!vm.uiState.value.settings.screenProtection && !vm.uiState.value.isAppLocked) {
                    window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
                }
            }
            else -> Unit
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val startupPrefs = getSharedPreferences("droidbeaver_prefs", MODE_PRIVATE)
        val initialSecure = startupPrefs.getBoolean("settings_screen_protection", false) ||
            startupPrefs.getBoolean("settings_lock_enabled", false)
        if (initialSecure || vm.uiState.value.settings.screenProtection || vm.uiState.value.isAppLocked) {
            window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
        ProcessLifecycleOwner.get().lifecycle.addObserver(processLifecycleObserver)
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
                CompositionLocalProvider(LocalScreenProtection provides secureWindow) {
                val str = L10n

                val screenRoute = when {
                    state.isAppLocked -> 0
                    state.showSettingsScreen -> 3
                    state.activeConnection == null -> 1
                    else -> 2
                }

                // 1-swipe Predictive Back with full-bleed underlying destination (no black side gaps):
                // - In Settings: immediately reveals previous screen underneath and exits on release.
                // - In DB Navigator: immediately reveals ConnectionsScreen underneath and disconnects on release.
                // - In Data/SQL/ER/Monitor: WorkspaceScreen's BackHandler returns to Navigator on 1st back.
                var predictiveBackProgress by remember { mutableFloatStateOf(0f) }
                var predictiveBackEdge by remember { mutableIntStateOf(BackEventCompat.EDGE_LEFT) }
                val density = LocalDensity.current

                LaunchedEffect(state.activeConnection?.id, state.showSettingsScreen) {
                    predictiveBackProgress = 0f
                }

                val canPredictiveBack = !state.isAppLocked && (
                    state.showSettingsScreen ||
                        (state.activeConnection != null && state.currentTab == WorkspaceTab.NAVIGATOR)
                    )

                PredictiveBackHandler(enabled = canPredictiveBack) { progressFlow ->
                    try {
                        progressFlow.collect { backEvent ->
                            predictiveBackProgress = backEvent.progress
                            predictiveBackEdge = backEvent.swipeEdge
                        }
                        predictiveBackProgress = 0f
                        if (state.showSettingsScreen) {
                            vm.closeSettings()
                        } else if (state.activeConnection != null) {
                            vm.disconnect()
                        }
                    } catch (_: CancellationException) {
                        predictiveBackProgress = 0f
                    }
                }

                val smoothBackProgress by animateFloatAsState(
                    targetValue = predictiveBackProgress,
                    animationSpec = if (predictiveBackProgress > 0f) {
                        spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessHigh)
                    } else {
                        spring(dampingRatio = 0.82f, stiffness = Spring.StiffnessMedium)
                    },
                    label = "predictiveBackProgress"
                )

                val emphasizedEasing = remember { CubicBezierEasing(0.05f, 0.7f, 0.1f, 1.0f) }

                LiquidFlowOverlayHost(
                    style = state.settings.liquidGlassStyle,
                    preset = state.settings.liquidMotionPreset,
                    darkTheme = darkTheme
                ) {
                    val liquidController = LocalLiquidFlowController.current
                    LaunchedEffect(screenRoute) {
                        liquidController?.dismissImmediate()
                    }
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(IdeColors.Background)
                            .hyperPointerTracker()
                    ) {
                    // Underlying destination rendered full-bleed (1.0 scale) so no black edge ever appears
                    if (smoothBackProgress > 0.002f && canPredictiveBack) {
                        val dimAlpha = 0.24f * (1f - smoothBackProgress)
                        Box(modifier = Modifier.fillMaxSize()) {
                            if (state.showSettingsScreen && state.activeConnection != null) {
                                WorkspaceScreen(state = state, viewModel = vm)
                            } else {
                                ConnectionsScreen(state = state, viewModel = vm, isPreviewOnly = true)
                            }
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .background(Color.Black.copy(alpha = dimAlpha))
                            )
                        }
                    }

                    // Active screen smoothly slides/shrinks over the full-bleed destination
                    val shiftSign = if (predictiveBackEdge == BackEventCompat.EDGE_LEFT) 1f else -1f
                    val backShiftPx = with(density) { 22.dp.toPx() } * smoothBackProgress * shiftSign
                    val backScale = 1f - 0.08f * smoothBackProgress
                    val backCornerDp = (24f * smoothBackProgress).dp

                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .graphicsLayer {
                                if (smoothBackProgress > 0.002f) {
                                    scaleX = backScale
                                    scaleY = backScale
                                    translationX = backShiftPx
                                    shadowElevation = with(density) { (18f * smoothBackProgress).dp.toPx() }
                                    shape = RoundedCornerShape(backCornerDp)
                                    clip = true
                                }
                            }
                    ) {
                        AnimatedContent(
                            targetState = screenRoute,
                            transitionSpec = {
                                if (targetState == 0 || initialState == 0) {
                                    EnterTransition.None togetherWith ExitTransition.None
                                } else {
                                    val isForward = targetState > initialState
                                    if (isForward) {
                                        (fadeIn(tween(240, easing = emphasizedEasing)) +
                                            slideInHorizontally(tween(260, easing = emphasizedEasing)) { it / 12 } +
                                            scaleIn(
                                                initialScale = 0.96f,
                                                animationSpec = tween(260, easing = emphasizedEasing)
                                            ))
                                            .togetherWith(
                                                fadeOut(tween(180, easing = emphasizedEasing)) +
                                                    scaleOut(
                                                        targetScale = 0.96f,
                                                        animationSpec = tween(220, easing = emphasizedEasing)
                                                    )
                                            )
                                    } else {
                                        (fadeIn(tween(220, easing = emphasizedEasing)) +
                                            scaleIn(
                                                initialScale = 0.96f,
                                                animationSpec = tween(240, easing = emphasizedEasing)
                                            ))
                                            .togetherWith(
                                                fadeOut(tween(190, easing = emphasizedEasing)) +
                                                    slideOutHorizontally(tween(230, easing = emphasizedEasing)) { it / 12 } +
                                                    scaleOut(
                                                        targetScale = 0.95f,
                                                        animationSpec = tween(230, easing = emphasizedEasing)
                                                    )
                                            )
                                    }
                                }
                            },
                            label = "rootScreenTransition"
                        ) { route ->
                            when (route) {
                                0 -> LockScreen(
                                    hasPin = state.settings.hasPin,
                                    failedAttempts = state.pinFailedAttempts,
                                    lockoutRemainingSec = state.pinLockoutRemainingSec,
                                    onVerifyPin = { pinChars -> vm.verifyPinAttempt(pinChars) },
                                    onTickLockout = { vm.refreshPinLockoutRemaining() },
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
                }
                }

                // Android Keystore key reset warning
                if (state.vaultKeyResetWarning && !state.isAppLocked) {
                    AlertDialog(
                        onDismissRequest = { vm.dismissVaultKeyResetWarning() },
                        properties = secureDialogProperties(),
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
                if (BuildConfig.SELF_UPDATE_ENABLED && !state.isAppLocked) {
                    state.availableUpdate?.let { update ->
                        val progress = state.updateDownloadProgress
                        AlertDialog(
                            onDismissRequest = { if (progress == null) vm.dismissUpdate() },
                            properties = secureDialogProperties(),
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
                                        if (progress < 0) {
                                            Text(str.indeterminateDownloadLabel, color = IdeColors.Success, fontSize = 12.sp)
                                            Spacer(Modifier.height(4.dp))
                                            LinearProgressIndicator(
                                                modifier = Modifier.fillMaxWidth(),
                                                color = IdeColors.Primary
                                            )
                                        } else {
                                            Text("${str.downloadingApk}: $progress%", color = IdeColors.Success, fontSize = 12.sp)
                                            Spacer(Modifier.height(4.dp))
                                            LinearProgressIndicator(
                                                progress = { progress / 100f },
                                                modifier = Modifier.fillMaxWidth(),
                                                color = IdeColors.Primary
                                            )
                                        }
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
    }

    override fun onDestroy() {
        ProcessLifecycleOwner.get().lifecycle.removeObserver(processLifecycleObserver)
        super.onDestroy()
    }

    private fun applyRefreshRateMode(highRefreshRate: Boolean) {
        runCatching {
            val currentDisplay = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                display
            } else {
                @Suppress("DEPRECATION")
                windowManager.defaultDisplay
            } ?: return
            val targetModeId = if (highRefreshRate) {
                val currentMode = currentDisplay.mode
                val sameResModes = currentDisplay.supportedModes.filter {
                    it.physicalWidth == currentMode.physicalWidth &&
                        it.physicalHeight == currentMode.physicalHeight
                }
                (sameResModes.ifEmpty { currentDisplay.supportedModes.toList() })
                    .maxByOrNull { it.refreshRate }
                    ?.modeId ?: 0
            } else {
                0
            }
            val params = window.attributes
            if (params.preferredDisplayModeId != targetModeId) {
                params.preferredDisplayModeId = targetModeId
                window.attributes = params
            }
        }
    }
}
