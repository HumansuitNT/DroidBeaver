package com.droidbeaver.app.ui.components

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.droidbeaver.app.ui.theme.IdeColors

/**
 * 3-step confirmation dialog for every destructive / delete action.
 */
@Composable
fun TripleConfirmDeleteDialog(
    title: String,
    description: String,
    onConfirmFinal: () -> Unit,
    onDismiss: () -> Unit
) {
    var step by remember { mutableIntStateOf(1) }

    val stepTitle = when (step) {
        1 -> "$title (Шаг 1 из 3)"
        2 -> "Подтвердите удаление (Шаг 2 из 3)"
        else -> "ПОСЛЕДНЕЕ ПРЕДУПРЕЖДЕНИЕ (Шаг 3 из 3)"
    }

    val stepText = when (step) {
        1 -> description
        2 -> "Вы уверены? Это действие нельзя отменить.\n\n$description"
        else -> "Нажмите «Удалить навсегда», чтобы окончательно выполнить удаление."
    }

    val confirmLabel = when (step) {
        1 -> "Да, продолжить (1/3)"
        2 -> "Точно удалить (2/3)"
        else -> "Удалить навсегда (3/3)"
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = IdeColors.Surface,
        title = {
            Text(
                text = stepTitle,
                color = if (step == 3) IdeColors.Error else IdeColors.OnSurface,
                fontWeight = FontWeight.Bold,
                fontSize = 15.sp
            )
        },
        text = {
            Column {
                LinearProgressIndicator(
                    progress = { step / 3f },
                    color = if (step == 3) IdeColors.Error else IdeColors.Warning
                )
                Spacer(Modifier.height(12.dp))
                Text(text = stepText, color = IdeColors.OnSurface, fontSize = 13.sp)
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    if (step < 3) {
                        step += 1
                    } else {
                        onConfirmFinal()
                    }
                },
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (step == 3) IdeColors.Error else IdeColors.Warning,
                    contentColor = Color.White
                )
            ) {
                Text(confirmLabel)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Отмена")
            }
        }
    )
}
