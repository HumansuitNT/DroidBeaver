package com.droidbeaver.app.ui.screens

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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import com.droidbeaver.app.ui.L10n
import com.droidbeaver.app.ui.components.HyperButton
import com.droidbeaver.app.ui.components.HyperButtonStyle
import com.droidbeaver.app.ui.components.hyperTactile
import com.droidbeaver.app.ui.theme.IdeColors
import kotlinx.coroutines.delay

@Composable
fun LockScreen(
    hasPin: Boolean,
    failedAttempts: Int,
    lockoutRemainingSec: Int,
    onVerifyPin: (CharArray) -> Boolean,
    onTickLockout: () -> Unit,
    onUnlocked: () -> Unit
) {
    val context = LocalContext.current
    val str = L10n
    var pinInput by remember { mutableStateOf("") }
    var errorMsg by remember { mutableStateOf<String?>(null) }

    val isLockedOut = lockoutRemainingSec > 0

    // Prefer BIOMETRIC_STRONG first; fallback to BIOMETRIC_WEAK | DEVICE_CREDENTIAL only if strong unavailable
    val biometricAuthenticators = remember(context) {
        val mgr = BiometricManager.from(context)
        val strong = BiometricManager.Authenticators.BIOMETRIC_STRONG
        val fallback = BiometricManager.Authenticators.BIOMETRIC_WEAK or
            BiometricManager.Authenticators.DEVICE_CREDENTIAL
        when {
            mgr.canAuthenticate(strong) == BiometricManager.BIOMETRIC_SUCCESS -> strong
            mgr.canAuthenticate(fallback) == BiometricManager.BIOMETRIC_SUCCESS -> fallback
            else -> 0
        }
    }
    val canUseBiometrics = biometricAuthenticators != 0

    LaunchedEffect(isLockedOut) {
        while (isLockedOut) {
            delay(1000L)
            onTickLockout()
        }
    }

    fun launchBiometric() {
        if (!canUseBiometrics) return
        val activity = context as? FragmentActivity ?: return
        val executor = ContextCompat.getMainExecutor(activity)
        val prompt = BiometricPrompt(
            activity,
            executor,
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    onUnlocked()
                }

                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    if (errorCode != BiometricPrompt.ERROR_NEGATIVE_BUTTON &&
                        errorCode != BiometricPrompt.ERROR_USER_CANCELED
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
        runCatching { prompt.authenticate(builder.build()) }
    }

    fun appendDigit(digit: String) {
        if (isLockedOut || pinInput.length >= 8) return
        pinInput += digit
        errorMsg = null
    }

    fun submitPin() {
        if (isLockedOut || pinInput.length < 4) return
        val chars = pinInput.toCharArray()
        val ok = try {
            onVerifyPin(chars)
        } finally {
            chars.fill('\u0000')
        }
        pinInput = ""
        errorMsg = if (ok) null else str.lockInvalidPin
    }

    LaunchedEffect(Unit) {
        if (canUseBiometrics) launchBiometric()
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(IdeColors.Background)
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
                    if (pinInput.isEmpty()) {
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
                        repeat(pinInput.length.coerceAtMost(8)) {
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
                                    enabled = !isLockedOut,
                                    onClick = { appendDigit(digit) }
                                )
                            }
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                        HyperPinIconKey(
                            icon = Icons.AutoMirrored.Filled.Backspace,
                            contentDescription = str.clear,
                            tint = IdeColors.OnSurface,
                            enabled = !isLockedOut && pinInput.isNotEmpty(),
                            onClick = {
                                if (pinInput.isNotEmpty()) {
                                    pinInput = pinInput.dropLast(1)
                                    errorMsg = null
                                }
                            }
                        )
                        HyperPinKey(
                            label = "0",
                            enabled = !isLockedOut,
                            onClick = { appendDigit("0") }
                        )
                        HyperPinIconKey(
                            icon = Icons.Default.Check,
                            contentDescription = str.lockUnlock,
                            tint = if (pinInput.length >= 4 && !isLockedOut) IdeColors.Primary else IdeColors.OnSurfaceMuted,
                            enabled = !isLockedOut && pinInput.length >= 4,
                            onClick = { submitPin() }
                        )
                    }
                }

                if (canUseBiometrics) {
                    Spacer(Modifier.height(4.dp))
                    HyperButton(
                        onClick = { launchBiometric() },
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
            .clickable(
                enabled = enabled,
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
            .clickable(
                enabled = enabled,
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick
            ),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = tint,
            modifier = Modifier.size(24.dp)
        )
    }
}
