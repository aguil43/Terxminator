package dev.terxminator.app.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.terxminator.app.AppViewModel
import dev.terxminator.app.BackupStep
import dev.terxminator.app.megabytes
import dev.terxminator.data.ImportMode

/** Mínimo para la contraseña de la copia: es lo único que protege las contraseñas y llaves que lleva. */
internal const val MIN_BACKUP_PASSWORD = 8

/** El paso de la copia de seguridad en curso, si hay alguno. */
@Composable
fun BackupDialogs(model: AppViewModel) {
    when (val step = model.backup) {
        is BackupStep.AskExport -> ExportDialog(
            onExport = { model.startExport(step.uri, it) },
            onCancel = model::cancelBackupStep,
        )
        is BackupStep.AskImport -> ImportDialog(
            onImport = { password, mode -> model.startImport(step.uri, password, mode) },
            onCancel = model::cancelBackupStep,
        )
        is BackupStep.Running -> {
            val bytes by model.backupBytes.collectAsStateWithLifecycle()
            ProgressDialog(step.label, bytes, onCancel = model::cancelRunningBackup)
        }
        null -> Unit
    }
}

/** [onExport] recibe la contraseña, que borra al terminar. */
@Composable
fun ExportDialog(onExport: (CharArray) -> Unit, onCancel: () -> Unit) {
    val password = rememberSecret()
    val repeated = rememberSecret()
    val short = password.text.length < MIN_BACKUP_PASSWORD
    val different = repeated.text.isNotEmpty() && repeated.text.toString() != password.text.toString()
    val valid = !short && repeated.text.toString() == password.text.toString()
    AlertDialog(
        onDismissRequest = onCancel,
        title = { Text("Exportar copia de seguridad") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(
                    "Lleva tus perfiles con sus contraseñas, tus llaves, los hosts conocidos y toda la carpeta " +
                        "personal (~). Solo la protege esta contraseña: si la olvidas, no se puede abrir.",
                )
                SecretField("Contraseña (mínimo $MIN_BACKUP_PASSWORD caracteres)", password)
                SecretField("Repite la contraseña", repeated)
                if (different) Text("No coinciden", color = MaterialTheme.colorScheme.error)
            }
        },
        confirmButton = {
            TextButton(enabled = valid, onClick = { password.secret()?.let(onExport) }) { Text("Exportar") }
        },
        dismissButton = { TextButton(onClick = onCancel) { Text("Cancelar") } },
    )
}

/** [onImport] recibe la contraseña, que borra al terminar. */
@Composable
fun ImportDialog(onImport: (CharArray, ImportMode) -> Unit, onCancel: () -> Unit) {
    val password = rememberSecret()
    var mode by remember { mutableStateOf(ImportMode.REPLACE) }
    AlertDialog(
        onDismissRequest = onCancel,
        title = { Text("Importar copia de seguridad") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                SecretField("Contraseña de la copia", password)
                Text("Si un perfil ya existe (mismo nombre, host, puerto y usuario):", Modifier.padding(top = 12.dp))
                ModeChoice("Reemplazarlo con el de la copia", mode == ImportMode.REPLACE) { mode = ImportMode.REPLACE }
                ModeChoice("Conservar el de este dispositivo", mode == ImportMode.SKIP) { mode = ImportMode.SKIP }
                Text(
                    "Los archivos de ~ nunca se sobrescriben: si ya existe uno con el mismo nombre, el de la " +
                        "copia se guarda como «nombre (1)». Si la contraseña no es la buena o el archivo está " +
                        "dañado, no se cambia nada.",
                    Modifier.padding(top = 12.dp),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        },
        confirmButton = {
            TextButton(enabled = password.text.isNotEmpty(), onClick = { password.secret()?.let { onImport(it, mode) } }) {
                Text("Importar")
            }
        },
        dismissButton = { TextButton(onClick = onCancel) { Text("Cancelar") } },
    )
}

@Composable
fun ProgressDialog(label: String, bytes: Long, onCancel: () -> Unit) {
    AlertDialog(
        onDismissRequest = { }, // solo con «Cancelar»: un toque fuera no debe detenerla
        properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false),
        title = { Text("$label…") },
        text = {
            Column {
                LinearProgressIndicator(Modifier.fillMaxWidth())
                Text(megabytes(bytes), Modifier.padding(top = 8.dp))
                Text(
                    "La contraseña se comprueba al empezar y puede tardar unos segundos.",
                    Modifier.padding(top = 8.dp),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        },
        confirmButton = { TextButton(onClick = onCancel) { Text("Cancelar") } },
    )
}

@Composable
private fun ModeChoice(label: String, selected: Boolean, onSelect: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().selectable(selected, role = Role.RadioButton, onClick = onSelect),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = null)
        Text(label)
    }
}

/** Campo de contraseña que se vacía al cerrar el diálogo. */
@Composable
private fun rememberSecret(): TextFieldState {
    val state = remember { TextFieldState() }
    DisposableEffect(state) { onDispose { state.clearText() } }
    return state
}
