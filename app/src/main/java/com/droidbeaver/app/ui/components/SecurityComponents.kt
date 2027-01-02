package com.droidbeaver.app.ui.components

import android.view.WindowManager
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.compose.ui.window.SecureFlagPolicy
import com.droidbeaver.app.ui.L10n
import com.droidbeaver.app.ui.SshHostKeyPrompt
import com.droidbeaver.app.ui.theme.IdeColors

val LocalScreenProtection = staticCompositionLocalOf { false }

@Composable
fun secureDialogProperties(
    dismissOnBackPress: Boolean = true,
    dismissOnClickOutside: Boolean = true,
    usePlatformDefaultWidth: Boolean = true,
    decorFitsSystemWindows: Boolean = true,
    screenProtection: Boolean = LocalScreenProtection.current
): DialogProperties = DialogProperties(
    dismissOnBackPress = dismissOnBackPress,
    dismissOnClickOutside = dismissOnClickOutside,
    securePolicy = if (screenProtection) SecureFlagPolicy.SecureOn else SecureFlagPolicy.Inherit,
    usePlatformDefaultWidth = usePlatformDefaultWidth,
    decorFitsSystemWindows = decorFitsSystemWindows
)

/**
 * Sets FLAG_SECURE on the current AlertDialog / Dialog window so sensitive dialogs
 * (passwords, SSH keys, PINs, encrypted backups) are also protected against screenshots.
 * Never clears FLAG_SECURE when [LocalScreenProtection] is active.
 */
@Composable
fun SecureDialogWindow(enabled: Boolean = LocalScreenProtection.current) {
    val view = LocalView.current
    val globalProtected = LocalScreenProtection.current
    val effectiveEnabled = enabled || globalProtected
    DisposableEffect(view, effectiveEnabled, globalProtected) {
        val window = (view.parent as? DialogWindowProvider)?.window
        if (window != null) {
            if (effectiveEnabled) {
                window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
            } else if (!globalProtected) {
                window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
            }
        }
        onDispose { }
    }
}

/**
 * SSH Host Key verification dialog supporting first-time TOFU trust and high-severity MitM key mismatch warnings.
 */
@Composable
fun SshHostKeyPromptDialog(
    prompt: SshHostKeyPrompt,
    screenProtection: Boolean,
    onAccept: () -> Unit,
    onDismiss: () -> Unit
) {
    val str = L10n
    val isMismatch = prompt.isMismatch
    val accent = if (isMismatch) IdeColors.Error else IdeColors.Warning
    val effectiveProtection = screenProtection || LocalScreenProtection.current

    AlertDialog(
        onDismissRequest = onDismiss,
        properties = secureDialogProperties(screenProtection = effectiveProtection),
        containerColor = IdeColors.Surface,
        title = {
            SecureDialogWindow(effectiveProtection)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(
                    imageVector = if (isMismatch) Icons.Default.Warning else Icons.Default.Security,
                    contentDescription = null,
                    tint = accent,
                    modifier = Modifier.size(22.dp)
                )
                Text(
                    text = if (isMismatch) str.sshKeyChangedTitle else str.sshUnknownHostTitle,
                    color = if (isMismatch) IdeColors.Error else IdeColors.OnSurface,
                    fontWeight = FontWeight.Bold,
                    fontSize = 15.sp
                )
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Surface(
                    color = accent.copy(alpha = 0.14f),
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(1.dp, accent.copy(alpha = 0.5f), RoundedCornerShape(8.dp))
                ) {
                    Text(
                        text = if (isMismatch) str.sshKeyChangedBody else str.sshUnknownHostBody,
                        color = if (isMismatch) IdeColors.Error else IdeColors.OnSurface,
                        fontSize = 12.sp,
                        fontWeight = if (isMismatch) FontWeight.SemiBold else FontWeight.Normal,
                        modifier = Modifier.padding(10.dp)
                    )
                }

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(IdeColors.Background, RoundedCornerShape(8.dp))
                        .border(1.dp, IdeColors.Border, RoundedCornerShape(8.dp))
                        .padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = "${str.sshHostLabel}: ${prompt.host}:${prompt.port}",
                        color = IdeColors.OnSurface,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = "${str.sshKeyTypeLabel}: ${prompt.keyType}",
                        color = IdeColors.OnSurfaceMuted,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.sp
                    )
                    if (isMismatch && !prompt.expectedFingerprint.isNullOrBlank()) {
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = str.sshExpectedFingerprintLabel,
                            color = IdeColors.OnSurfaceMuted,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = prompt.expectedFingerprint,
                            color = IdeColors.Success,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp
                        )
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = str.sshActualFingerprintLabel,
                            color = IdeColors.Error,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = prompt.fingerprint,
                            color = IdeColors.Error,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold
                        )
                    } else {
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = str.sshFingerprintLabel,
                            color = IdeColors.OnSurfaceMuted,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = prompt.fingerprint,
                            color = IdeColors.Primary,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = onAccept,
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (isMismatch) IdeColors.Error else IdeColors.Primary,
                    contentColor = Color.White
                )
            ) {
                Text(
                    text = if (isMismatch) str.sshReplaceKeyAndConnect else str.sshTrustAndConnect,
                    fontSize = 12.sp
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(str.cancel)
            }
        }
    )
}
