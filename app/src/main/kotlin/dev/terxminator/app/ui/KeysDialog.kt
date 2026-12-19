package dev.terxminator.app.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.terxminator.app.AppViewModel
import dev.terxminator.data.StoredKey
import dev.terxminator.ssh.ProfileAuth

/** Estado de la pantalla de llaves. En el ViewModel por lo mismo que [ProfileForm]: lleva un secreto. */
class KeysForm {
    var changing by mutableStateOf<StoredKey?>(null)
    var deleting by mutableStateOf<StoredKey?>(null)
    val passphrase = TextFieldState()

    fun stopChanging() {
        passphrase.clearText()
        changing = null
    }
}

@Composable
fun KeysDialog(form: KeysForm, model: AppViewModel, onClose: () -> Unit) {
    val keys by model.keys.collectAsStateWithLifecycle()
    val profiles by model.profiles.collectAsStateWithLifecycle()
    fun users(key: StoredKey) = profiles.filter { it.auth == ProfileAuth.Key(key.id) }.map { it.label }

    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("Llaves SSH") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                if (keys.isEmpty()) Text("No hay llaves. Se importan al crear o editar un perfil.")
                keys.forEach { key ->
                    val users = users(key)
                    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                        Text(key.label)
                        Text(
                            (if (key.hasPassphrase) "Con passphrase" else "Sin passphrase") + " · " +
                                if (users.isEmpty()) "sin usar" else "la usan: ${users.joinToString()}",
                            style = MaterialTheme.typography.bodySmall,
                        )
                        FlowRow {
                            TextButton(onClick = { form.changing = key }) {
                                Text(if (key.hasPassphrase) "Cambiar passphrase" else "Poner passphrase")
                            }
                            TextButton(enabled = users.isEmpty(), onClick = { form.deleting = key }) { Text("Eliminar") }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text("Cerrar") } },
    )

    form.changing?.let { key ->
        val removing = form.passphrase.text.isEmpty()
        AlertDialog(
            onDismissRequest = form::stopChanging,
            title = { Text("Passphrase de ${key.label}") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    SecretField(if (key.hasPassphrase) "Nueva passphrase (vacía = quitarla)" else "Nueva passphrase", form.passphrase)
                    Text(
                        "Cambia solo la copia guardada en esta app. El archivo original y el servidor siguen igual.",
                        Modifier.padding(top = 8.dp),
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            },
            confirmButton = {
                TextButton(
                    enabled = !removing || key.hasPassphrase,
                    onClick = {
                        model.changePassphrase(key, form.passphrase.secret())
                        form.stopChanging()
                    },
                ) { Text(if (removing && key.hasPassphrase) "Quitar passphrase" else "Guardar") }
            },
            dismissButton = { TextButton(onClick = form::stopChanging) { Text("Cancelar") } },
        )
    }

    form.deleting?.let { key ->
        AlertDialog(
            onDismissRequest = { form.deleting = null },
            title = { Text("¿Eliminar ${key.label}?") },
            text = { Text("No se puede deshacer. Para volver a usarla tendrás que importar el archivo original.") },
            confirmButton = {
                TextButton(onClick = { model.deleteKey(key); form.deleting = null }) { Text("Eliminar") }
            },
            dismissButton = { TextButton(onClick = { form.deleting = null }) { Text("Cancelar") } },
        )
    }
}
