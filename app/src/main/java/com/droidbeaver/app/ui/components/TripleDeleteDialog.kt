package com.droidbeaver.app.ui.components

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.droidbeaver.app.model.DeleteConfirmMode
import com.droidbeaver.app.ui.L10n
import com.droidbeaver.app.ui.theme.IdeColors

@Composable
fun TripleConfirmDeleteDialog(
    title: String,
    description: String,
    confirmMode: DeleteConfirmMode = DeleteConfirmMode.TRIPLE,
    allowSkipForLocal: Boolean = false,
    onConfirmFinal: () -> Unit,
    onDismiss: () -> Unit
) {
    val str = L10n
    if (confirmMode == DeleteConfirmMode.OFF && allowSkipForLocal) {
        LaunchedEffect(title, description, confirmMode) { onConfirmFinal() }
        return
    }

    val totalSteps = if (confirmMode == DeleteConfirmMode.SINGLE) 1 else 3
    var step by remember(title, description, confirmMode) { mutableIntStateOf(1) }

    val isFinal = step >= totalSteps
    val stepTitle = when {
        totalSteps == 1 -> title
        step == 1 -> "$title ${str.deleteStep1Suffix}"
        step == 2 -> str.deleteStep2Title
        else -> str.deleteStep3Title
    }

    val stepText = when {
        totalSteps == 1 -> description
        step == 1 -> description
        step == 2 -> "${str.deleteStep2Prefix}\n\n$description"
        else -> str.deleteStep3Text
    }

    val confirmLabel = when {
        totalSteps == 1 -> str.delete
        step == 1 -> str.deleteBtn1
        step == 2 -> str.deleteBtn2
        else -> str.deleteBtn3
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        properties = secureDialogProperties(),
        containerColor = IdeColors.Surface,
        title = {
            Text(
                text = stepTitle,
                color = if (isFinal) IdeColors.Error else IdeColors.OnSurface,
                fontWeight = FontWeight.Bold,
                fontSize = 15.sp
            )
        },
        text = {
            Column {
                if (totalSteps > 1) {
                    LinearProgressIndicator(
                        progress = { step / totalSteps.toFloat() },
                        modifier = Modifier.fillMaxWidth(),
                        color = if (isFinal) IdeColors.Error else IdeColors.Warning
                    )
                    Spacer(Modifier.height(12.dp))
                }
                Text(text = stepText, color = IdeColors.OnSurface, fontSize = 13.sp)
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    if (step < totalSteps) step += 1 else onConfirmFinal()
                },
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (isFinal) IdeColors.Error else IdeColors.Warning,
                    contentColor = if (isFinal) Color.White else IdeColors.OnWarning
                )
            ) {
                Text(confirmLabel)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(str.cancel) }
        }
    )
}
