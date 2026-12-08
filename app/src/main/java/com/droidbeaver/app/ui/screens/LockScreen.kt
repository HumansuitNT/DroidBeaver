package com.droidbeaver.app.ui.screens

import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Fingerprint
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import com.droidbeaver.app.ui.theme.IdeColors

@Composable
fun LockScreen(
    expectedPin: String,
    onUnlocked: () -> Unit
) {
    val context = LocalContext.current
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
            .setTitle("Вход в DroidBeaver Pro")
            .setSubtitle("Подтвердите личность для доступа к базам данных")
            .setAllowedAuthenticators(
                BiometricManager.Authenticators.BIOMETRIC_WEAK or
                    BiometricManager.Authenticators.DEVICE_CREDENTIAL
            )
            .build()
        runCatching { prompt.authenticate(info) }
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
            modifier = Modifier.widthIn(max = 340.dp)
        ) {
            Icon(
                imageVector = Icons.Default.Lock,
                contentDescription = null,
                tint = IdeColors.Primary,
                modifier = Modifier.size(52.dp)
            )
            Text(
                text = "DroidBeaver Pro заблокирован",
                color = IdeColors.OnSurface,
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold
            )

            if (expectedPin.isNotBlank()) {
                OutlinedTextField(
                    value = pinInput,
                    onValueChange = { v ->
                        pinInput = v.filter { it.isDigit() }.take(8)
                        errorMsg = null
                        if (pinInput == expectedPin) onUnlocked()
                    },
                    label = { Text("Введите PIN-код") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                    modifier = Modifier.fillMaxWidth()
                )
                Button(
                    onClick = {
                        if (pinInput == expectedPin) onUnlocked()
                        else errorMsg = "Неверный PIN-код"
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Разблокировать")
                }
            }

            if (canUseBiometrics) {
                OutlinedButton(
                    onClick = { launchBiometric() },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.Default.Fingerprint, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text("Войти по биометрии / экрану")
                }
            }

            if (expectedPin.isBlank() && !canUseBiometrics) {
                Button(onClick = onUnlocked) {
                    Text("Продолжить")
                }
            }

            errorMsg?.let {
                Text(it, color = IdeColors.Error, fontSize = 12.sp)
            }
        }
    }
}
