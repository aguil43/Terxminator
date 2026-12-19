package dev.terxminator.app.ui

import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.terxminator.app.AppViewModel
import dev.terxminator.app.Transfer
import dev.terxminator.ssh.OnConflict

/** Pide un nombre de archivo o carpeta. Con [keepExtension] deja sin seleccionar la extensión. */
@Composable
fun NameDialog(
    title: String,
    action: String,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
    initial: String = "",
    keepExtension: Boolean = false,
) {
    val name = rememberTextFieldState(initial, TextRange(0, selectionEnd(initial, keepExtension)))
    val focus = remember { FocusRequester() }
    val text = name.text.toString()
    val problem = nameProblem(text)
    val valid = text.isNotEmpty() && problem == null && text != initial
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            OutlinedTextField(
                state = name,
                modifier = Modifier.focusRequester(focus),
                label = { Text("Nombre") },
                isError = problem != null,
                supportingText = problem?.let { { Text(it) } },
                lineLimits = TextFieldLineLimits.SingleLine,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                onKeyboardAction = { if (valid) onConfirm(text) },
            )
        },
        confirmButton = { TextButton(enabled = valid, onClick = { onConfirm(text) }) { Text(action) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancelar") } },
    )
    LaunchedEffect(Unit) { focus.requestFocus() }
}

internal fun selectionEnd(name: String, keepExtension: Boolean): Int =
    if (keepExtension) name.lastIndexOf('.').takeIf { it > 0 } ?: name.length else name.length

internal fun nameProblem(name: String): String? = when {
    '/' in name -> "El nombre no puede llevar «/»"
    name == "." || name == ".." -> "Ese nombre está reservado"
    name.isNotEmpty() && name.isBlank() -> "El nombre no puede ser solo espacios"
    else -> null
}

/** Subidas detenidas porque algo ya existe, aunque su ventana de archivos esté cerrada. */
@Composable
fun UploadConflictDialog(model: AppViewModel) {
    val transfers by model.transfers.collectAsStateWithLifecycle()
    val transfer = transfers.firstOrNull { it.status is Transfer.Status.Conflict } ?: return
    val paths = (transfer.status as Transfer.Status.Conflict).paths
    AlertDialog(
        onDismissRequest = { }, // hay que elegir: un toque fuera no debe decidir
        title = { Text(if (paths.size == 1) "Ya existe: ${paths.single()}" else "Ya existen ${paths.size} archivos") },
        text = {
            val listed = if (paths.size == 1) "" else {
                val more = if (paths.size > SHOWN) "\n… y ${paths.size - SHOWN} más" else ""
                paths.take(SHOWN).joinToString("\n") + more + "\n\n"
            }
            Text(
                "${transfer.label}. Todavía no se ha subido nada.\n\n$listed" +
                    "Sobrescribir no se puede deshacer, y si la subida se corta, el archivo del servidor " +
                    "queda incompleto.",
            )
        },
        confirmButton = {
            TextButton(onClick = { model.resolveConflict(transfer.id, OnConflict.SKIP) }) { Text("Omitir existentes") }
        },
        dismissButton = {
            Row {
                TextButton(onClick = { model.cancelTransfer(transfer.id) }) { Text("Cancelar") }
                TextButton(onClick = { model.resolveConflict(transfer.id, OnConflict.OVERWRITE) }) { Text("Sobrescribir") }
            }
        },
    )
}

private const val SHOWN = 5
