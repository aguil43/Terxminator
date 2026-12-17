package dev.terxminator.app.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.terxminator.app.AppViewModel
import dev.terxminator.ssh.ProfileAuth
import dev.terxminator.ssh.SshProfile

/** Usa remember y no rememberSaveable: los secretos no deben acabar en el estado guardado. */
@Composable
fun ProfileEditor(initial: SshProfile?, model: AppViewModel, onClose: () -> Unit) {
    val keys by model.keys.collectAsStateWithLifecycle()
    var label by remember { mutableStateOf(initial?.label.orEmpty()) }
    var host by remember { mutableStateOf(initial?.host.orEmpty()) }
    var port by remember { mutableStateOf((initial?.port ?: 22).toString()) }
    var username by remember { mutableStateOf(initial?.username.orEmpty()) }
    var startup by remember { mutableStateOf(initial?.startupCommand.orEmpty()) }
    var auth by remember { mutableStateOf<ProfileAuth>(initial?.auth ?: ProfileAuth.Password) }
    var password by remember { mutableStateOf("") }
    var passphrase by remember { mutableStateOf("") }

    val importKey = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            model.importKey(uri, passphrase.takeIf { it.isNotEmpty() }?.toCharArray())
            passphrase = ""
        }
    }

    val portNumber = port.toIntOrNull()?.takeIf { it in 1..65535 }
    val hadPassword = initial?.auth == ProfileAuth.Password
    val valid = host.isNotBlank() && username.isNotBlank() && portNumber != null &&
        (auth is ProfileAuth.Key || password.isNotEmpty() || hadPassword)

    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(if (initial == null) "Nuevo perfil" else "Editar perfil") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Field("Nombre", label) { label = it }
                Field("Host", host, KeyboardType.Uri) { host = it }
                Field("Puerto", port, KeyboardType.Number) { port = it }
                Field("Usuario", username, KeyboardType.Ascii) { username = it }
                Field("Comando inicial (p. ej. tmux new -A -s main)", startup, KeyboardType.Ascii) { startup = it }

                Choice("Contraseña", auth == ProfileAuth.Password) { auth = ProfileAuth.Password }
                if (auth == ProfileAuth.Password) {
                    Field(if (hadPassword) "Contraseña (vacía = sin cambios)" else "Contraseña", password, KeyboardType.Password) {
                        password = it
                    }
                }
                keys.forEach { key ->
                    val option = ProfileAuth.Key(key.id)
                    Choice("Llave: ${key.label}", auth == option) { auth = option }
                }
                Field("Passphrase de la llave (escríbela antes de importar)", passphrase, KeyboardType.Password) { passphrase = it }
                TextButton(onClick = { importKey.launch(arrayOf("*/*")) }) { Text("Importar llave privada") }
            }
        },
        confirmButton = {
            TextButton(
                enabled = valid,
                onClick = {
                    model.save(
                        SshProfile(
                            id = initial?.id ?: 0,
                            label = label.ifBlank { host }.trim(),
                            host = host.trim(),
                            port = portNumber ?: 22,
                            username = username.trim(),
                            auth = auth,
                            startupCommand = startup.trim().ifEmpty { null },
                        ),
                        password.takeIf { it.isNotEmpty() }?.toCharArray(),
                    )
                    onClose()
                },
            ) { Text("Guardar") }
        },
        dismissButton = {
            Row {
                if (initial != null) {
                    TextButton(onClick = { model.delete(initial); onClose() }) { Text("Eliminar") }
                }
                TextButton(onClick = onClose) { Text("Cancelar") }
            }
        },
    )
}

@Composable
private fun Field(label: String, value: String, type: KeyboardType = KeyboardType.Text, onChange: (String) -> Unit) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        label = { Text(label) },
        singleLine = true,
        visualTransformation =
            if (type == KeyboardType.Password) PasswordVisualTransformation() else VisualTransformation.None,
        keyboardOptions = KeyboardOptions(keyboardType = type, autoCorrectEnabled = false),
    )
}

@Composable
private fun Choice(label: String, selected: Boolean, onSelect: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        RadioButton(selected = selected, onClick = onSelect)
        Text(label)
    }
}
