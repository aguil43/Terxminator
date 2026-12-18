package dev.terxminator.app.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.terxminator.app.AppViewModel
import dev.terxminator.app.Diagnostics
import dev.terxminator.app.KeyTrace
import dev.terxminator.app.TermlibBackend
import dev.terxminator.session.SessionState
import dev.terxminator.session.TerminalSession
import dev.terxminator.ssh.SshFailure
import dev.terxminator.ssh.SshProfile
import org.connectbot.terminal.Terminal

/** UI mínima para validar la Fase 1. Las ventanas en cascada la sustituyen en la Fase 2. */
@Composable
fun AppScreen(model: AppViewModel = viewModel()) {
    val profiles by model.profiles.collectAsStateWithLifecycle()
    val sessions by model.sessions.collectAsStateWithLifecycle()
    val selectedId by model.selected.collectAsStateWithLifecycle()
    val files by model.files.collectAsStateWithLifecycle()
    val message by model.message.collectAsStateWithLifecycle()
    var showLog by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<ProfileDraft?>(null) }
    val selected = sessions.firstOrNull { it.id == selectedId }

    Row(Modifier.fillMaxSize().safeDrawingPadding()) {
        LazyColumn(Modifier.width(260.dp)) {
            item {
                Header("Perfiles") {
                    TextButton(onClick = { editing = ProfileDraft(null) }) { Text("Nuevo") }
                }
            }
            items(profiles, key = { "p${it.id}" }) { profile ->
                ProfileRow(profile, onOpen = { model.open(profile) }, onEdit = { editing = ProfileDraft(profile) })
            }
            item {
                Header("Sesiones") { TextButton(onClick = { showLog = true }) { Text("Registro") } }
            }
            items(sessions, key = { "s${it.id}" }) { session ->
                SessionRow(session, session.id == selectedId, { model.select(session.id) }, { model.close(session) })
            }
        }
        VerticalDivider()
        Box(Modifier.weight(1f)) {
            if (selected == null) {
                Text("Abre un perfil para empezar", Modifier.align(Alignment.Center))
            } else {
                key(selected.id) { SessionPane(selected, model) }
            }
        }
        files?.takeIf { it.sessionId == selectedId }?.let { state ->
            VerticalDivider()
            if (selected != null) FilesPane(state, selected, model, Modifier.width(340.dp))
        }
    }

    editing?.let { draft -> ProfileEditor(draft.profile, model, onClose = { editing = null }) }
    if (showLog) DiagnosticsDialog(onClose = { showLog = false })
    message?.let {
        AlertDialog(
            onDismissRequest = model::dismissMessage,
            confirmButton = { TextButton(onClick = model::dismissMessage) { Text("Aceptar") } },
            text = { Text(it) },
        )
    }
}

/** profile = null: perfil nuevo. */
private class ProfileDraft(val profile: SshProfile?)

@Composable
private fun Header(title: String, action: @Composable () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(start = 16.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
        action()
    }
}

@Composable
private fun ProfileRow(profile: SshProfile, onOpen: () -> Unit, onEdit: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onOpen), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(horizontal = 16.dp, vertical = 8.dp)) {
            Text(profile.label)
            Text("${profile.username}@${profile.host}:${profile.port}", style = MaterialTheme.typography.bodySmall)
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
            Text("${session.id} · ${session.profile.label}", color = color)
            Text(state.describe(), style = MaterialTheme.typography.bodySmall)
        }
        TextButton(onClick = onClose) { Text("Cerrar") }
    }
}

@Composable
private fun SessionPane(session: TerminalSession, model: AppViewModel) {
    val state by session.state.collectAsStateWithLifecycle()
    Column(Modifier.fillMaxSize()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(state.describe(), Modifier.weight(1f).padding(horizontal = 16.dp))
            if (state is SessionState.Failed || state is SessionState.Ended) {
                TextButton(onClick = session::reconnect) { Text("Reconectar") }
            }
            var tracing by remember { mutableStateOf(KeyTrace.enabled) }
            TextButton(onClick = {
                tracing = !tracing
                KeyTrace.enabled = tracing
                Diagnostics.log("Traza de teclas " + if (tracing) "activada" else "desactivada")
            }) { Text(if (tracing) "Traza: sí" else "Traza: no") }
            TextButton(onClick = { model.showFiles(session) }, enabled = state is SessionState.Online) {
                Text("Archivos")
            }
        }
        Terminal(
            terminalEmulator = (session.backend as TermlibBackend).emulator,
            modifier = Modifier.weight(1f).fillMaxWidth(),
            keyboardEnabled = true,
            onInterceptKey = { event ->
                KeyTrace.key(event.nativeKeyEvent)
                false
            },
        )
    }
    if (state is SessionState.Online) HuaweiNotice()
    when (val failure = (state as? SessionState.Failed)?.failure) {
        is SshFailure.HostKeyUnknown -> AlertDialog(
            onDismissRequest = { },
            title = { Text("¿Confiar en ${failure.key.host}?") },
            text = { Text("Es la primera conexión. Comprueba la huella ${failure.key.type}:\n\n${failure.key.fingerprint}") },
            confirmButton = {
                TextButton(onClick = { model.run { session.trustHostKey(failure) } }) { Text("Confiar") }
            },
            dismissButton = { TextButton(onClick = { model.close(session) }) { Text("Cancelar") } },
        )
        is SshFailure.HostKeyChanged -> AlertDialog(
            onDismissRequest = { },
            title = { Text("La clave de ${failure.key.host} ha cambiado") },
            text = {
                Text(
                    "Alguien podría estar suplantando al servidor. Continúa solo si sabes que se ha " +
                        "reinstalado o ha cambiado sus claves.\n\nNueva huella: ${failure.key.fingerprint}",
                )
            },
            confirmButton = { TextButton(onClick = { model.close(session) }) { Text("Desconectar") } },
            dismissButton = {
                TextButton(onClick = { model.run { session.forgetHostKey() } }) { Text("Olvidar la anterior") }
            },
        )
        else -> Unit
    }
}

private fun SessionState.describe(): String = when (this) {
    SessionState.Connecting -> "Conectando…"
    SessionState.Online -> "Conectada"
    is SessionState.Reconnecting -> "Reconectando (intento $attempt): $cause"
    is SessionState.Failed -> "Error: ${failure.message}"
    is SessionState.Ended -> "Terminada" + (exitStatus?.let { " (código $it)" } ?: "")
}
