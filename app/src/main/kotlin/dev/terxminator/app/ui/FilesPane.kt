package dev.terxminator.app.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.terxminator.app.AppViewModel
import dev.terxminator.app.FilesState
import dev.terxminator.session.TerminalSession
import dev.terxminator.ssh.EntryType
import dev.terxminator.ssh.RemoteEntry
import dev.terxminator.ssh.SftpSession

@Composable
fun FilesPane(state: FilesState, session: TerminalSession, model: AppViewModel, modifier: Modifier = Modifier) {
    // Saveable: la tablet puede girar mientras está abierto el selector del sistema.
    var chosenPath by rememberSaveable { mutableStateOf<String?>(null) }
    var deleting by remember { mutableStateOf<RemoteEntry?>(null) }
    val idle = state.busy == null

    val downloadTo = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        val entry = state.entries.firstOrNull { it.path == chosenPath }
        if (uri != null && entry != null) model.download(session, entry, uri)
        chosenPath = null
    }
    val uploadFiles = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) model.uploadFiles(session, uris)
    }
    val uploadTree = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) model.uploadTree(session, uri)
    }

    Column(modifier) {
        Text(state.path, Modifier.padding(12.dp), style = MaterialTheme.typography.titleSmall)
        Row {
            TextButton(enabled = idle, onClick = { uploadFiles.launch(arrayOf("*/*")) }) { Text("Subir") }
            TextButton(enabled = idle, onClick = { uploadTree.launch(null) }) { Text("Subir carpeta") }
            TextButton(onClick = model::hideFiles) { Text(if (idle) "Cerrar" else "Cancelar") }
        }
        state.busy?.let {
            Text(it, Modifier.padding(horizontal = 12.dp), style = MaterialTheme.typography.bodySmall)
            LinearProgressIndicator(Modifier.fillMaxWidth())
        }
        LazyColumn(Modifier.weight(1f)) {
            if (state.path.isNotEmpty() && state.path != "/") {
                item {
                    TextButton(enabled = idle, onClick = { model.browse(session, SftpSession.join(state.path, "..")) }) {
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
                    Row {
                        if (!isDirectory) {
                            Text("${entry.size} B", Modifier.padding(top = 12.dp), style = MaterialTheme.typography.bodySmall)
                        }
                        TextButton(enabled = idle, onClick = { chosenPath = entry.path; downloadTo.launch(null) }) { Text("Descargar") }
                        TextButton(enabled = idle, onClick = { deleting = entry }) { Text("Borrar") }
                    }
                }
            }
        }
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
