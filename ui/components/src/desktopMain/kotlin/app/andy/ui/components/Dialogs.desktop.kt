package app.andy.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogWindow
import androidx.compose.ui.window.rememberDialogState
import app.andy.desktop.ApplyMacWindowChrome
import app.andy.desktop.macTitleBarContentInset
import app.andy.ui.theme.Panel
import app.andy.ui.components.destructiveButtonColors
import app.andy.ui.theme.TextPrimary
import app.andy.ui.theme.TextSecondary

/**
 * A native window is required on desktop because embedded Swing/Metal surfaces paint above
 * Compose's in-window AlertDialog layer. This keeps destructive confirmations actionable over
 * bug-replay video and other heavyweight content.
 */
@Composable
actual fun ConfirmationDialog(
    confirmation: PendingConfirmation,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    DialogWindow(
        onCloseRequest = onDismiss,
        state = rememberDialogState(width = 440.dp, height = 230.dp),
        title = confirmation.title,
        resizable = false,
        alwaysOnTop = true,
    ) {
        val dialogSurface = app.andy.ui.theme.AndyColors.SurfacePopover
        ApplyMacWindowChrome(dialogSurface)
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = dialogSurface,
            shape = RoundedCornerShape(0.dp),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(
                        start = 20.dp,
                        end = 20.dp,
                        top = 20.dp + macTitleBarContentInset,
                        bottom = 20.dp,
                    ),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    confirmation.title,
                    color = TextPrimary,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 16.sp,
                    letterSpacing = (-0.2).sp,
                )
                Text(
                    confirmation.message,
                    color = TextSecondary,
                    fontSize = 13.sp,
                    lineHeight = 19.sp,
                    modifier = Modifier.weight(1f),
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                ) {
                    OutlinedButton(onClick = onDismiss) { Text("Cancel") }
                    val neutralLabel = confirmation.neutralLabel
                    val onNeutral = confirmation.onNeutral
                    if (neutralLabel != null && onNeutral != null) {
                        OutlinedButton(onClick = onNeutral) { Text(neutralLabel) }
                    }
                    Button(
                        onClick = onConfirm,
                        colors = destructiveButtonColors(),
                    ) { Text(confirmation.confirmLabel) }
                }
            }
        }
    }
}
