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
import androidx.compose.material.icons.filled.Fingerprint
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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

@Composable
fun LockScreen(
    expectedPin: String,
    onUnlocked: () -> Unit
) {
    val context = LocalContext.current
    val str = L10n
    var pinInput by remember { mutableStateOf("") }
    var errorMsg by remember { mutableStateOf<String?>(null) }

    val canUseBiometrics = remember(context) {
        val mgr = BiometricManager.from(context)
        mgr.canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_WEAK or BiometricManager.Authenticators.DEVICE_CREDENTIAL) ==
            BiometricManager.BIOMETRIC_SUCCESS
    }

    fun launchBiometric() {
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
                    errorMsg = errString.toString()
                }
            }
        )
        val info = BiometricPrompt.PromptInfo.Builder()
            .setTitle(str.lockBiometricTitle)
            .setSubtitle(str.lockBiometricSubtitle)
            .setAllowedAuthenticators(
                BiometricManager.Authenticators.BIOMETRIC_WEAK or
                    BiometricManager.Authenticators.DEVICE_CREDENTIAL
            )
            .build()
        runCatching { prompt.authenticate(info) }
    }

    fun appendDigit(digit: String) {
        if (pinInput.length >= 8) return
        val next = pinInput + digit
        pinInput = next
        errorMsg = null
        if (next == expectedPin) {
            onUnlocked()
        } else if (next.length >= expectedPin.length) {
            errorMsg = str.lockInvalidPin
            pinInput = ""
        }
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
            verticalArrangement = Arrangement.spacedBy(16.dp),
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

            if (expectedPin.isNotBlank()) {
                Text(
                    text = str.lockEnterPin,
                    color = IdeColors.OnSurfaceMuted,
                    fontSize = 12.sp
                )

                // Animated PIN indicator dots
                val dotCount = expectedPin.length.coerceIn(4, 8)
                Row(
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(vertical = 4.dp)
                ) {
                    repeat(dotCount) { idx ->
                        val filled = idx < pinInput.length
                        val dotColor by animateColorAsState(
                            targetValue = if (filled) IdeColors.Primary else IdeColors.SurfaceVariant,
                            animationSpec = tween(160),
                            label = "pinDotColor"
                        )
                        val dotScale by animateFloatAsState(
                            targetValue = if (filled) 1.25f else 1f,
                            animationSpec = spring(dampingRatio = 0.45f, stiffness = Spring.StiffnessMedium),
                            label = "pinDotScale"
                        )
                        Box(
                            modifier = Modifier
                                .size(13.dp)
                                .graphicsLayer {
                                    scaleX = dotScale
                                    scaleY = dotScale
                                }
                                .clip(CircleShape)
                                .background(dotColor)
                                .border(
                                    1.dp,
                                    if (filled) IdeColors.Primary else IdeColors.Border,
                                    CircleShape
                                )
                        )
                    }
                }

                // HyperOS 4 Tactile 3D-Tilt Numeric Keypad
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
                                    onClick = { appendDigit(digit) }
                                )
                            }
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                        if (canUseBiometrics) {
                            HyperPinIconKey(
                                icon = Icons.Default.Fingerprint,
                                contentDescription = str.lockBiometrics,
                                tint = IdeColors.Primary,
                                onClick = { launchBiometric() }
                            )
                        } else {
                            Spacer(Modifier.size(68.dp))
                        }
                        HyperPinKey(
                            label = "0",
                            onClick = { appendDigit("0") }
                        )
                        HyperPinIconKey(
                            icon = Icons.AutoMirrored.Filled.Backspace,
                            contentDescription = str.clear,
                            tint = IdeColors.OnSurface,
                            onClick = {
                                if (pinInput.isNotEmpty()) {
                                    pinInput = pinInput.dropLast(1)
                                    errorMsg = null
                                }
                            }
                        )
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

            if (expectedPin.isBlank() && !canUseBiometrics) {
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

            errorMsg?.let {
                Text(it, color = IdeColors.Error, fontSize = 12.sp, fontWeight = FontWeight.Medium)
            }
        }
    }
}

@Composable
private fun HyperPinKey(
    label: String,
    onClick: () -> Unit
) {
    val shape = CircleShape
    Box(
        modifier = Modifier
            .size(68.dp)
            .hyperTactile(
                pressedScale = 0.90f,
                maxTiltDeg = 10f,
                maxShiftDp = 2.dp,
                glowColor = IdeColors.Primary,
                glowAlpha = 0.22f
            )
            .clip(shape)
            .background(IdeColors.Surface)
            .border(1.dp, IdeColors.Border.copy(alpha = 0.8f), shape)
            .clickable(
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
    onClick: () -> Unit
) {
    val shape = CircleShape
    Box(
        modifier = Modifier
            .size(68.dp)
            .hyperTactile(
                pressedScale = 0.90f,
                maxTiltDeg = 10f,
                maxShiftDp = 2.dp,
                glowColor = tint,
                glowAlpha = 0.22f
            )
            .clip(shape)
            .background(IdeColors.SurfaceVariant.copy(alpha = 0.65f))
            .border(1.dp, IdeColors.Border.copy(alpha = 0.6f), shape)
            .clickable(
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
