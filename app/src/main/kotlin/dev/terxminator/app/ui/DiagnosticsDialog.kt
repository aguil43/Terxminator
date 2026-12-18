package dev.terxminator.app.ui

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.terxminator.app.Diagnostics

@Composable
fun DiagnosticsDialog(onClose: () -> Unit) {
    val context = LocalContext.current
    val events by Diagnostics.events.collectAsStateWithLifecycle()
    val report = (listOf(Diagnostics.device(), Diagnostics.restrictions(context)) + events).joinToString("\n")
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("Registro") },
        text = {
            Text(
                report,
                Modifier.verticalScroll(rememberScrollState()),
                fontFamily = FontFamily.Monospace,
                style = MaterialTheme.typography.bodySmall,
            )
        },
        confirmButton = {
            TextButton(onClick = {
                context.getSystemService(ClipboardManager::class.java)
                    .setPrimaryClip(ClipData.newPlainText("Registro de Terxminator", report))
            }) { Text("Copiar") }
        },
        dismissButton = {
            Row {
                TextButton(onClick = Diagnostics::clear) { Text("Vaciar") }
                TextButton(onClick = onClose) { Text("Cerrar") }
            }
        },
    )
}
