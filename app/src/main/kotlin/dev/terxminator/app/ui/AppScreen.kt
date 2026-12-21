package dev.terxminator.app.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.VerticalDivider
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.terxminator.app.AppViewModel
import dev.terxminator.app.PendingPaste
import dev.terxminator.session.SessionState
import dev.terxminator.session.TerminalSession
import dev.terxminator.session.ssh.hostKeys
import dev.terxminator.ssh.SshFailure
import kotlinx.coroutines.launch

/** A partir de este ancho la barra lateral cabe junto a las ventanas. */
private val WIDE = 1000.dp

@Composable
fun AppScreen(model: AppViewModel = viewModel()) {
    val sessions by model.sessions.collectAsStateWithLifecycle()
    val layout by model.workspace.layout.collectAsStateWithLifecycle()
    val message by model.message.collectAsStateWithLifecycle()
    var showLog by remember { mutableStateOf(false) }

    BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding()) {
        val wide = maxWidth >= WIDE
        val scope = rememberCoroutineScope()
        var sidebarOpen by rememberSaveable { mutableStateOf(true) }
        val drawer = rememberDrawerState(DrawerValue.Closed)

        val closeDrawer: () -> Unit = { scope.launch { drawer.close() } }
        val toggleMenu: () -> Unit =
            if (wide) ({ sidebarOpen = !sidebarOpen }) else ({ scope.launch { drawer.open() } })
        val sidebar = @Composable { modifier: Modifier ->
            Sidebar(
                model = model,
                selectedId = layout.focused?.content?.sessionId,
                // En vertical el cajón tapa el terminal: se cierra al elegir una sesión.
                onChosen = { if (!wide) closeDrawer() },
                onShowLog = { showLog = true },
                modifier = modifier,
            )
        }

        if (wide) {
            Row(Modifier.fillMaxSize()) {
                AnimatedVisibility(sidebarOpen, enter = expandHorizontally(), exit = shrinkHorizontally()) {
                    Row {
                        sidebar(Modifier.width(280.dp).fillMaxHeight())
                        VerticalDivider()
                    }
                }
                WindowHost(model, onMenu = toggleMenu, modifier = Modifier.weight(1f))
            }
        } else {
            ModalNavigationDrawer(
                drawerState = drawer,
                // Abrir solo con el botón: deslizar desde el borde chocaría con los gestos del terminal.
                gesturesEnabled = drawer.isOpen,
                drawerContent = { ModalDrawerSheet(Modifier.width(300.dp)) { sidebar(Modifier.fillMaxSize()) } },
            ) {
                WindowHost(model, onMenu = toggleMenu, modifier = Modifier.fillMaxSize())
            }
        }
    }

    sessions.forEach { session -> key(session.id) { SessionDialogs(session, model) } }
    if (sessions.isNotEmpty()) HuaweiNotice()
    model.profileForm?.let { form -> ProfileEditor(form, model, onClose = model::closeProfileForm) }
    model.keysForm?.let { form -> KeysDialog(form, model, onClose = model::closeKeys) }
    UploadConflictDialog(model)
    BackupDialogs(model)
    model.pendingPaste?.let { PasteDialog(it, onPaste = model::confirmPaste, onCancel = model::cancelPaste) }
    if (showLog) DiagnosticsDialog(onClose = { showLog = false })
    message?.let {
        AlertDialog(
            onDismissRequest = model::dismissMessage,
            confirmButton = { TextButton(onClick = model::dismissMessage) { Text("Aceptar") } },
            text = { Text(it) },
        )
    }
}

/** Avisos de una sesión, aunque su ventana esté minimizada. */
@Composable
private fun SessionDialogs(session: TerminalSession, model: AppViewModel) {
    val state by session.state.collectAsStateWithLifecycle()
    val hostKeys = session.hostKeys
    when (val failure = (state as? SessionState.Failed)?.cause) {
        is SshFailure.HostKeyUnknown -> if (hostKeys != null) AlertDialog(
            onDismissRequest = { },
            title = { Text("¿Confiar en ${failure.key.host}?") },
            text = { Text("Es la primera conexión. Comprueba la huella ${failure.key.type}:\n\n${failure.key.fingerprint}") },
            confirmButton = {
                TextButton(onClick = { model.run { hostKeys.trust(failure) } }) { Text("Confiar") }
            },
            dismissButton = { TextButton(onClick = { model.close(session) }) { Text("Cancelar") } },
        )
        is SshFailure.HostKeyChanged -> if (hostKeys != null) AlertDialog(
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
                TextButton(onClick = { model.run { hostKeys.forgetHostKey() } }) { Text("Olvidar la anterior") }
            },
        )
        else -> Unit
    }
}

internal fun SessionState.describe(): String = when (this) {
    SessionState.Connecting -> "Conectando…"
    SessionState.Online -> "Conectada"
    is SessionState.Reconnecting -> "Reconectando (intento $attempt): $cause"
    is SessionState.Failed -> "Error: $message"
    is SessionState.Ended -> "Terminada" + (exitStatus?.let { " (código $it)" } ?: "")
}

/** Varias líneas en un programa que no protege el pegado: cada una se ejecutaría al momento. */
@Composable
fun PasteDialog(paste: PendingPaste, onPaste: () -> Unit, onCancel: () -> Unit) {
    val shown = paste.text.trimEnd('\r').split('\r')
    val preview = shown.take(PREVIEW_LINES).joinToString("\n") { it.take(PREVIEW_WIDTH) } +
        if (shown.size > PREVIEW_LINES) "\n…" else ""
    AlertDialog(
        onDismissRequest = onCancel,
        title = { Text("¿Pegar ${paste.lines} líneas?") },
        text = {
            Text(
                "El programa no protege el pegado: cada línea se ejecutará en cuanto llegue.\n\n$preview",
            )
        },
        confirmButton = { TextButton(onClick = onPaste) { Text("Pegar") } },
        dismissButton = { TextButton(onClick = onCancel) { Text("Cancelar") } },
    )
}

private const val PREVIEW_LINES = 6
private const val PREVIEW_WIDTH = 80
