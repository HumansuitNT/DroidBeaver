package com.droidbeaver.app.ui.screens

import android.content.Context
import android.os.Build
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Backspace
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Fingerprint
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.droidbeaver.app.ui.L10n
import com.droidbeaver.app.ui.components.HyperButton
import com.droidbeaver.app.ui.components.HyperButtonStyle
import com.droidbeaver.app.ui.components.hyperTactile
import com.droidbeaver.app.ui.theme.IdeColors
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private const val MAX_PIN_LENGTH = 8
private const val MIN_PIN_LENGTH = 4

private class BiometricPromptHolder {
    var activePrompt: BiometricPrompt? = null
}

private fun resolveBiometricAuthenticators(context: Context, hasPin: Boolean): Int {
    val mgr = BiometricManager.from(context)
    val strong = BiometricManager.Authenticators.BIOMETRIC_STRONG
    val weakOrCred = BiometricManager.Authenticators.BIOMETRIC_WEAK or
        BiometricManager.Authenticators.DEVICE_CREDENTIAL
    val deviceCred = BiometricManager.Authenticators.DEVICE_CREDENTIAL

    return if (!hasPin) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val strongOrCred = strong or deviceCred
            when {
                mgr.canAuthenticate(strongOrCred) == BiometricManager.BIOMETRIC_SUCCESS -> strongOrCred
                mgr.canAuthenticate(weakOrCred) == BiometricManager.BIOMETRIC_SUCCESS -> weakOrCred
                mgr.canAuthenticate(deviceCred) == BiometricManager.BIOMETRIC_SUCCESS -> deviceCred
                else -> 0
            }
        } else {
            when {
                mgr.canAuthenticate(weakOrCred) == BiometricManager.BIOMETRIC_SUCCESS -> weakOrCred
                mgr.canAuthenticate(deviceCred) == BiometricManager.BIOMETRIC_SUCCESS -> deviceCred
                else -> 0
            }
        }
    } else {
        when {
            mgr.canAuthenticate(strong) == BiometricManager.BIOMETRIC_SUCCESS -> strong
            mgr.canAuthenticate(weakOrCred) == BiometricManager.BIOMETRIC_SUCCESS -> weakOrCred
            mgr.canAuthenticate(deviceCred) == BiometricManager.BIOMETRIC_SUCCESS -> deviceCred
            else -> 0
        }
    }
}

@Composable
fun LockScreen(
    hasPin: Boolean,
    failedAttempts: Int,
    lockoutRemainingSec: Int,
    onVerifyPin: suspend (CharArray) -> Boolean,
    onTickLockout: () -> Unit,
    onUnlocked: () -> Unit
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val coroutineScope = rememberCoroutineScope()
    val str = L10n

    val pinBuffer = remember { CharArray(MAX_PIN_LENGTH) }
    var pinLength by remember { mutableIntStateOf(0) }
    var isVerifying by remember { mutableStateOf(false) }
    var errorMsg by remember { mutableStateOf<String?>(null) }
    val promptHolder = remember { BiometricPromptHolder() }

    val isLockedOut = lockoutRemainingSec > 0

    var biometricAuthenticators by remember(context, hasPin) {
        mutableIntStateOf(resolveBiometricAuthenticators(context, hasPin))
    }
    val canUseBiometrics = biometricAuthenticators != 0

    DisposableEffect(Unit) {
        onDispose {
            pinBuffer.fill('\u0000')
            promptHolder.activePrompt?.cancelAuthentication()
            promptHolder.activePrompt = null
        }
    }

    DisposableEffect(lifecycleOwner, context, hasPin) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                biometricAuthenticators = resolveBiometricAuthenticators(context, hasPin)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    LaunchedEffect(isLockedOut) {
        if (isLockedOut) {
            pinBuffer.fill('\u0000')
            pinLength = 0
        }
        while (isLockedOut) {
            delay(1000L)
            onTickLockout()
        }
    }

    fun launchBiometric() {
        if (!canUseBiometrics || isVerifying) return
        val activity = context as? FragmentActivity ?: return
        promptHolder.activePrompt?.cancelAuthentication()
        promptHolder.activePrompt = null

        val executor = ContextCompat.getMainExecutor(activity)
        val prompt = BiometricPrompt(
            activity,
            executor,
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    promptHolder.activePrompt = null
                    pinBuffer.fill('\u0000')
                    pinLength = 0
                    onUnlocked()
                }

                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    promptHolder.activePrompt = null
                    if (errorCode != BiometricPrompt.ERROR_NEGATIVE_BUTTON &&
                        errorCode != BiometricPrompt.ERROR_USER_CANCELED &&
                        errorCode != BiometricPrompt.ERROR_CANCELED
                    ) {
                        errorMsg = errString.toString()
                    }
                }
            }
        )
        val builder = BiometricPrompt.PromptInfo.Builder()
            .setTitle(str.lockBiometricTitle)
            .setSubtitle(str.lockBiometricSubtitle)
            .setAllowedAuthenticators(biometricAuthenticators)
        if ((biometricAuthenticators and BiometricManager.Authenticators.DEVICE_CREDENTIAL) == 0) {
            builder.setNegativeButtonText(if (hasPin) str.lockEnterPin else str.cancel)
        }
        promptHolder.activePrompt = prompt
        runCatching {
            prompt.authenticate(builder.build())
        }.onFailure {
            promptHolder.activePrompt = null
        }
    }

    fun appendDigit(digit: Char) {
        if (isLockedOut || isVerifying || pinLength >= pinBuffer.size) return
        pinBuffer[pinLength] = digit
        pinLength += 1
        errorMsg = null
    }

    fun backspaceDigit() {
        if (isLockedOut || isVerifying || pinLength <= 0) return
        pinLength -= 1
        pinBuffer[pinLength] = '\u0000'
        errorMsg = null
    }

    fun submitPin() {
        if (isLockedOut || isVerifying || pinLength < MIN_PIN_LENGTH) return
        val copy = pinBuffer.copyOfRange(0, pinLength)
        pinBuffer.fill('\u0000')
        pinLength = 0
        isVerifying = true
        errorMsg = null
        coroutineScope.launch {
            val ok = try {
                onVerifyPin(copy)
            } finally {
                copy.fill('\u0000')
                pinBuffer.fill('\u0000')
                isVerifying = false
            }
            errorMsg = if (ok) null else str.lockInvalidPin
        }
    }

    LaunchedEffect(Unit) {
        if (canUseBiometrics && !isLockedOut) launchBiometric()
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(IdeColors.Background)
            .systemBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(24.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(14.dp),
            modifier = Modifier.widthIn(max = 320.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(64.dp)
                    .clip(RoundedCornerShape(20.dp))
                    .background(IdeColors.PrimaryContainer)
                    .border(1.dp, IdeColors.Primary.copy(alpha = 0.5f), RoundedCornerShape(20.dp)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Default.Lock,
                    contentDescription = null,
                    tint = IdeColors.Primary,
                    modifier = Modifier.size(32.dp)
                )
            }
            Text(
                text = str.lockTitle,
                color = IdeColors.OnSurface,
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold
            )

            if (isLockedOut) {
                Surface(
                    color = IdeColors.Error.copy(alpha = 0.14f),
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(1.dp, IdeColors.Error.copy(alpha = 0.5f), RoundedCornerShape(14.dp))
                ) {
                    Text(
                        text = "${str.lockTooManyAttemptsPrefix} ${lockoutRemainingSec}${str.lockSecondsSuffix}",
                        color = IdeColors.Error,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(12.dp)
                    )
                }
            }

            if (hasPin) {
                Text(
                    text = str.lockEnterPin,
                    color = IdeColors.OnSurfaceMuted,
                    fontSize = 12.sp
                )

                // Dynamic entered PIN indicator dots (up to 8) — never leaks stored PIN length
                Row(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .height(26.dp)
                        .padding(vertical = 4.dp)
                ) {
                    if (isVerifying) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                            color = IdeColors.Primary
                        )
                    } else if (pinLength == 0) {
                        repeat(6) {
                            Box(
                                modifier = Modifier
                                    .size(11.dp)
                                    .clip(CircleShape)
                                    .background(IdeColors.SurfaceVariant.copy(alpha = 0.6f))
                                    .border(1.dp, IdeColors.Border, CircleShape)
                            )
                        }
                    } else {
                        repeat(pinLength.coerceAtMost(MAX_PIN_LENGTH)) {
                            val dotColor by animateColorAsState(
                                targetValue = IdeColors.Primary,
                                animationSpec = tween(140),
                                label = "pinDotColor"
                            )
                            val dotScale by animateFloatAsState(
                                targetValue = 1.2f,
                                animationSpec = spring(dampingRatio = 0.45f, stiffness = Spring.StiffnessMedium),
                                label = "pinDotScale"
                            )
                            Box(
                                modifier = Modifier
                                    .size(12.dp)
                                    .graphicsLayer {
                                        scaleX = dotScale
                                        scaleY = dotScale
                                    }
                                    .clip(CircleShape)
                                    .background(dotColor)
                                    .border(1.dp, IdeColors.Primary, CircleShape)
                            )
                        }
                    }
                }

                // HyperOS 4 Tactile 3D-Tilt Numeric Keypad with explicit OK / Unlock button
                val keypadEnabled = !isLockedOut && !isVerifying
                val rows = listOf(
                    listOf("1", "2", "3"),
                    listOf("4", "5", "6"),
                    listOf("7", "8", "9")
                )
                Column(
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    rows.forEach { row ->
                        Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                            row.forEach { digit ->
                                HyperPinKey(
                                    label = digit,
                                    enabled = keypadEnabled,
                                    onClick = { appendDigit(digit[0]) }
                                )
                            }
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                        HyperPinIconKey(
                            icon = Icons.AutoMirrored.Filled.Backspace,
                            contentDescription = str.clear,
                            tint = IdeColors.OnSurface,
                            enabled = keypadEnabled && pinLength > 0,
                            onClick = { backspaceDigit() }
                        )
                        HyperPinKey(
                            label = "0",
                            enabled = keypadEnabled,
                            onClick = { appendDigit('0') }
                        )
                        HyperPinIconKey(
                            icon = Icons.Default.Check,
                            contentDescription = str.lockUnlock,
                            tint = if (pinLength >= MIN_PIN_LENGTH && keypadEnabled) IdeColors.Primary else IdeColors.OnSurfaceMuted,
                            enabled = keypadEnabled && pinLength >= MIN_PIN_LENGTH,
                            onClick = { submitPin() }
                        )
                    }
                }

                if (canUseBiometrics) {
                    Spacer(Modifier.height(4.dp))
                    HyperButton(
                        onClick = { launchBiometric() },
                        enabled = !isVerifying,
                        style = HyperButtonStyle.TONAL,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Default.Fingerprint, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(str.lockBiometrics, fontWeight = FontWeight.SemiBold, fontSize = 12.sp)
                    }
                }
            } else if (canUseBiometrics) {
                HyperButton(
                    onClick = { launchBiometric() },
                    enabled = !isVerifying,
                    style = HyperButtonStyle.FILLED,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.Default.Fingerprint, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(str.lockBiometrics, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                }
            }

            if (!hasPin && !canUseBiometrics) {
                Surface(
                    color = IdeColors.Warning.copy(alpha = 0.14f),
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(1.dp, IdeColors.Warning.copy(alpha = 0.5f), RoundedCornerShape(14.dp))
                ) {
                    Text(
                        text = str.lockNoMethodFallback,
                        color = IdeColors.OnSurface,
                        fontSize = 12.sp,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(12.dp)
                    )
                }
            }

            if (!isLockedOut) {
                errorMsg?.let { msg ->
                    val suffix = if (failedAttempts > 0) " ($failedAttempts)" else ""
                    Text(
                        text = "$msg$suffix",
                        color = IdeColors.Error,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        textAlign = TextAlign.Center
                    )
                }
            }
        }
    }
}

@Composable
private fun HyperPinKey(
    label: String,
    enabled: Boolean = true,
    onClick: () -> Unit
) {
    val shape = CircleShape
    Box(
        modifier = Modifier
            .size(68.dp)
            .alpha(if (enabled) 1f else 0.4f)
            .then(
                if (enabled) {
                    Modifier.hyperTactile(
                        pressedScale = 0.90f,
                        maxTiltDeg = 10f,
                        maxShiftDp = 2.dp,
                        glowColor = IdeColors.Primary,
                        glowAlpha = 0.22f
                    )
                } else {
                    Modifier
                }
            )
            .clip(shape)
            .background(IdeColors.Surface)
            .border(1.dp, IdeColors.Border.copy(alpha = 0.8f), shape)
            .semantics(mergeDescendants = true) {
                contentDescription = label
                role = Role.Button
            }
            .clickable(
                enabled = enabled,
                role = Role.Button,
                onClickLabel = label,
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick
            ),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            color = IdeColors.OnSurface,
            fontSize = 22.sp,
            fontWeight = FontWeight.SemiBold
        )
    }
}

@Composable
private fun HyperPinIconKey(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    contentDescription: String?,
    tint: Color,
    enabled: Boolean = true,
    onClick: () -> Unit
) {
    val shape = CircleShape
    Box(
        modifier = Modifier
            .size(68.dp)
            .alpha(if (enabled) 1f else 0.4f)
            .then(
                if (enabled) {
                    Modifier.hyperTactile(
                        pressedScale = 0.90f,
                        maxTiltDeg = 10f,
                        maxShiftDp = 2.dp,
                        glowColor = tint,
                        glowAlpha = 0.22f
                    )
                } else {
                    Modifier
                }
            )
            .clip(shape)
            .background(IdeColors.SurfaceVariant.copy(alpha = 0.65f))
            .border(1.dp, IdeColors.Border.copy(alpha = 0.6f), shape)
            .semantics {
                if (contentDescription != null) {
                    this.contentDescription = contentDescription
                }
                role = Role.Button
            }
            .clickable(
                enabled = enabled,
                role = Role.Button,
                onClickLabel = contentDescription,
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick
            ),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = tint,
            modifier = Modifier.size(24.dp)
        )
    }
}
