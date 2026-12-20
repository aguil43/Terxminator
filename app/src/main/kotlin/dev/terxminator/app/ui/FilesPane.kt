package dev.terxminator.app.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.unit.dp
import dev.terxminator.app.AppViewModel
import dev.terxminator.app.FilesState
import dev.terxminator.app.PickFiles
import dev.terxminator.app.PickFolder
import dev.terxminator.app.Transfer
import dev.terxminator.app.isLocal
import dev.terxminator.session.TerminalSession
import dev.terxminator.session.local.HomeFiles
import dev.terxminator.ssh.EntryType
import dev.terxminator.ssh.FileAccess
import dev.terxminator.ssh.RemoteEntry

@Composable
fun FilesPane(state: FilesState, session: TerminalSession, model: AppViewModel, modifier: Modifier = Modifier) {
    // Saveable: la tablet puede girar mientras está abierto el selector del sistema.
    var chosenPath by rememberSaveable { mutableStateOf<String?>(null) }
    var deleting by remember { mutableStateOf<RemoteEntry?>(null) }
    var creating by rememberSaveable { mutableStateOf(false) }
    var renamingPath by rememberSaveable { mutableStateOf<String?>(null) }
    val transfers by model.transfers.collectAsStateWithLifecycle()
    val idle = state.busy == null

    val downloadTo = rememberLauncherForActivityResult(remember { PickFolder(excludeHome = session.isLocal) }) { uri ->
        val entry = state.entries.firstOrNull { it.path == chosenPath }
        if (uri != null && entry != null) model.download(session, entry, uri)
        chosenPath = null
    }
    val uploadFiles = rememberLauncherForActivityResult(remember { PickFiles(excludeHome = session.isLocal) }) { uris ->
        if (uris.isNotEmpty()) model.uploadFiles(session, uris)
    }
    val uploadTree = rememberLauncherForActivityResult(remember { PickFolder(excludeHome = session.isLocal) }) { uri ->
        if (uri != null) model.uploadTree(session, uri)
    }

    Column(modifier) {
        Text(state.path, Modifier.padding(12.dp), style = MaterialTheme.typography.titleSmall)
        FlowRow { // las ventanas del mosaico pueden ser estrechas
            TextButton(enabled = idle && state.path.isNotEmpty(), onClick = { uploadFiles.launch(arrayOf("*/*")) }) { Text(if (session.isLocal) "Importar" else "Subir") }
            TextButton(enabled = idle && state.path.isNotEmpty(), onClick = { uploadTree.launch(null) }) { Text(if (session.isLocal) "Importar carpeta" else "Subir carpeta") }
            TextButton(enabled = idle && state.path.isNotEmpty(), onClick = { creating = true }) { Text("Nueva carpeta") }
            // Una shell puede haber cambiado la carpeta mientras se mira.
            TextButton(enabled = idle && state.path.isNotEmpty(), onClick = { model.browse(session, state.path) }) { Text("Actualizar") }
            if (state.path.isEmpty()) {
                TextButton(enabled = idle, onClick = { model.loadFiles(session) }) { Text("Reintentar") }
            }
        }
        transfers.filter { it.sessionId == session.id }.forEach { TransferRow(it, model) }
        state.busy?.let {
            Text(it, Modifier.padding(horizontal = 12.dp), style = MaterialTheme.typography.bodySmall)
            LinearProgressIndicator(Modifier.fillMaxWidth())
        }
        LazyColumn(Modifier.weight(1f)) {
            if (state.path.isNotEmpty() && state.path != "/" && state.path != HomeFiles.HOME) {
                item {
                    TextButton(enabled = idle, onClick = { model.browse(session, FileAccess.join(state.path, "..")) }) {
                        Text("↑ Directorio superior")
                    }
                }
            }
            items(state.entries, key = { it.path }) { entry ->
                val isDirectory = entry.type == EntryType.DIRECTORY
                Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)) {
                    Text(
                        if (isDirectory) "${entry.name}/" else entry.name,
                        Modifier.fillMaxWidth().clickable(enabled = idle && isDirectory) { model.browse(session, entry.path) },
                    )
                    FlowRow {
                        if (!isDirectory) {
                            Text("${entry.size} B", Modifier.padding(top = 12.dp), style = MaterialTheme.typography.bodySmall)
                        }
                        TextButton(enabled = idle, onClick = { chosenPath = entry.path; downloadTo.launch(null) }) { Text(if (session.isLocal) "Exportar" else "Descargar") }
                        TextButton(enabled = idle, onClick = { renamingPath = entry.path }) { Text("Renombrar") }
                        TextButton(enabled = idle, onClick = { deleting = entry }) { Text("Borrar") }
                    }
                }
            }
        }
    }

    if (creating) {
        NameDialog(
            title = "Nueva carpeta",
            action = "Crear",
            onDismiss = { creating = false },
            onConfirm = { model.createDirectory(session, state.path, it); creating = false },
        )
    }
    state.entries.firstOrNull { it.path == renamingPath }?.let { entry ->
        NameDialog(
            title = "Renombrar ${entry.name}",
            action = "Renombrar",
            initial = entry.name,
            keepExtension = entry.type != EntryType.DIRECTORY,
            onDismiss = { renamingPath = null },
            onConfirm = { model.rename(session, entry, it); renamingPath = null },
        )
    }
    deleting?.let { entry ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("¿Borrar ${entry.name}?") },
            text = { Text(if (entry.type == EntryType.DIRECTORY) "Se borrará con todo su contenido." else "No se puede deshacer.") },
            confirmButton = {
                TextButton(onClick = { model.delete(session, entry); deleting = null }) { Text("Borrar") }
            },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("Cancelar") } },
        )
    }
}

@Composable
fun TransferRow(transfer: Transfer, model: AppViewModel) {
    Row(Modifier.fillMaxWidth().padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(transfer.label, style = MaterialTheme.typography.bodyMedium)
            Text(transfer.status.describe(), style = MaterialTheme.typography.bodySmall)
            val running = transfer.status as? Transfer.Status.Running
            if (running != null) {
                val percent = running.percent
                if (percent == null) {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                } else {
                    LinearProgressIndicator(progress = { percent / 100f }, modifier = Modifier.fillMaxWidth())
                }
            }
        }
        if (transfer.finished) {
            TextButton(onClick = { model.dismissTransfer(transfer.id) }) { Text("Quitar") }
        } else {
            TextButton(onClick = { model.cancelTransfer(transfer.id) }) { Text("Cancelar") }
        }
    }
}

private fun Transfer.Status.describe(): String = when (this) {
    Transfer.Status.Queued -> "En cola"
    is Transfer.Status.Running ->
        if (file.isEmpty()) "Preparando…" else file + (percent?.let { " · $it %" } ?: "")
    is Transfer.Status.Conflict -> "Esperando tu decisión: ya existen ${paths.size}"
    is Transfer.Status.Done -> summary
    is Transfer.Status.Failed -> "Error: $message"
    Transfer.Status.Cancelled -> "Cancelada"
}
