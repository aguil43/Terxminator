package dev.terxminator.app.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.activity.compose.rememberLauncherForActivityResult
import dev.terxminator.app.AppViewModel
import dev.terxminator.app.OpenBackup
import dev.terxminator.app.SaveBackup
import java.time.LocalDate
import dev.terxminator.session.TerminalSession
import dev.terxminator.ssh.SshProfile

/** Terminal local, perfiles, sesiones abiertas y transferencias. [onChosen]: se abrió o eligió una sesión. */
@Composable
fun Sidebar(
    model: AppViewModel,
    selectedId: Long?,
    onChosen: () -> Unit,
    onShowLog: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val profiles by model.profiles.collectAsStateWithLifecycle()
    val sessions by model.sessions.collectAsStateWithLifecycle()
    val transfers by model.transfers.collectAsStateWithLifecycle()

    LazyColumn(modifier) {
        item {
            LocalRow(onOpen = {
                model.openLocal()
                onChosen()
            })
        }
        item {
            Header("Perfiles") {
                TextButton(onClick = model::showKeys) { Text("Llaves") }
                TextButton(onClick = { model.editProfile(null) }) { Text("Nuevo") }
            }
        }
        items(profiles, key = { "p${it.id}" }) { profile ->
            ProfileRow(
                profile,
                onOpen = {
                    model.open(profile)
                    onChosen()
                },
                onEdit = { model.editProfile(profile) },
            )
        }
        item { Header("Sesiones") { TextButton(onClick = onShowLog) { Text("Registro") } } }
        items(sessions, key = { "s${it.id}" }) { session ->
            SessionRow(
                session,
                selected = session.id == selectedId,
                onSelect = {
                    model.select(session.id)
                    onChosen()
                },
                onClose = { model.close(session) },
            )
        }
        if (transfers.isNotEmpty()) {
            item { Header("Transferencias") { } }
            items(transfers, key = { "t${it.id}" }) { TransferRow(it, model) }
        }
        item {
            Header("Copia de seguridad") { }
            BackupRow(model)
        }
        item {
            Header("Teclado") { }
            KeyboardSwitch(model.avoidScreenKeyboard, model::changeAvoidScreenKeyboard)
        }
    }
}

/** Exportar e importar perfiles, llaves, hosts conocidos y la carpeta personal. */
@Composable
private fun BackupRow(model: AppViewModel) {
    val save = rememberLauncherForActivityResult(SaveBackup()) { uri -> if (uri != null) model.exportTo(uri) }
    val open = rememberLauncherForActivityResult(OpenBackup()) { uri -> if (uri != null) model.importFrom(uri) }
    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp)) {
        TextButton(onClick = { save.launch("terxminator-${LocalDate.now()}.terxbackup") }) { Text("Exportar") }
        TextButton(onClick = { open.launch(arrayOf("*/*")) }) { Text("Importar") }
    }
}

@Composable
private fun Header(title: String, action: @Composable () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(start = 16.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
        action()
    }
}

@Composable
private fun KeyboardSwitch(checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .toggleable(value = checked, role = Role.Switch, onValueChange = onChange)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            "Con teclado físico, no abrir solo el de pantalla",
            Modifier.weight(1f).padding(end = 8.dp),
            style = MaterialTheme.typography.bodyMedium,
        )
        Switch(checked = checked, onCheckedChange = null)
    }
}

@Composable
private fun LocalRow(onOpen: () -> Unit) {
    Column(Modifier.fillMaxWidth().clickable(onClick = onOpen).padding(horizontal = 16.dp, vertical = 8.dp)) {
        Text("Terminal local")
        Text("Abre una shell en este dispositivo", style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun ProfileRow(profile: SshProfile, onOpen: () -> Unit, onEdit: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onOpen), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(horizontal = 16.dp, vertical = 8.dp)) {
            Text(profile.label, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                "${profile.username}@${profile.host}:${profile.port}",
                style = MaterialTheme.typography.bodySmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        TextButton(onClick = onEdit) { Text("Editar") }
    }
}

@Composable
private fun SessionRow(session: TerminalSession, selected: Boolean, onSelect: () -> Unit, onClose: () -> Unit) {
    val state by session.state.collectAsStateWithLifecycle()
    Row(Modifier.fillMaxWidth().clickable(onClick = onSelect), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(horizontal = 16.dp, vertical = 8.dp)) {
            val color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
            Text("${session.id} · ${session.title}", color = color, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(state.describe(), style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        TextButton(onClick = onClose) { Text("Cerrar") }
    }
}
