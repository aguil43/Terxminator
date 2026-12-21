package dev.terxminator.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.connectbot.terminal.VTermKey

/** Acción sobre la ventana enfocada. */
class BarAction(val label: String, val run: () -> Unit)

/**
 * Barra inferior: menú, teclas que faltan en los teclados táctiles y, tras «⋯», las acciones de la
 * ventana enfocada en su lugar. Usa pointerInput y no botones ni menús emergentes: podrían tomar el
 * foco, y el terminal perdería su conexión con el teclado.
 *
 * [onPaste] pega el portapapeles en el terminal enfocado. [sendKey] envía una tecla de libvterm al terminal enfocado (TerminalEmulator.dispatchKey); es null si la
 * ventana enfocada no es un terminal. [onKeyboard] abre o cierra el teclado
 * en pantalla; es null cuando ya se abre solo.
 */
@Composable
fun BottomBar(
    onMenu: () -> Unit,
    onPaste: (() -> Unit)? = null,
    sendKey: ((mask: Int, key: Int) -> Unit)?,
    modifiers: StickyModifiers,
    title: String,
    actions: List<BarAction>,
    onKeyboard: (() -> Unit)?,
) {
    var showActions by remember { mutableStateOf(false) }
    val open = showActions && actions.isNotEmpty()
    Row(
        Modifier.fillMaxWidth().height(44.dp).padding(horizontal = 4.dp, vertical = 2.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ActionKey("☰", "Menú", onTap = onMenu)
        when {
            open -> {
                Text(
                    title,
                    Modifier.weight(1.5f).padding(horizontal = 8.dp),
                    style = MaterialTheme.typography.labelLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                actions.forEach { action ->
                    ActionKey(action.label, action.label, weight = 1.3f) {
                        showActions = false
                        action.run()
                    }
                }
            }
            sendKey != null -> TerminalKeys(sendKey, modifiers)
            else -> Spacer(Modifier.weight(8f))
        }
        if (!open && onPaste != null) ActionKey("Pegar", "Pegar", weight = 1.3f, onTap = onPaste)
        if (!open && sendKey != null && onKeyboard != null) {
            ActionKey("⌨", "Teclado en pantalla", onTap = onKeyboard)
        }
        if (actions.isNotEmpty()) {
            ActionKey(if (open) "Teclas" else "⋯", if (open) "Volver a las teclas" else "Acciones de la ventana") {
                showActions = !open
            }
        }
    }
}

@Composable
private fun RowScope.TerminalKeys(sendKey: (mask: Int, key: Int) -> Unit, modifiers: StickyModifiers) {
    // libvterm elige la secuencia según el modo que haya pedido la aplicación remota (p. ej. Neovim).
    fun send(key: Int, mask: Int = modifiers.mask) {
        sendKey(mask, key)
        modifiers.clearTransients()
    }
    // Siempre sin modificadores: Ctrl+Esc no es un Esc para el programa remoto.
    Key("Esc", "Escape") { send(VTermKey.ESCAPE, mask = 0) }
    StickyKey("Ctrl", modifiers.ctrl) { modifiers.ctrl = it }
    StickyKey("Alt", modifiers.alt) { modifiers.alt = it }
    Key("Tab", "Tabulador") { send(VTermKey.TAB) }
    Key("←", "Izquierda", repeats = true) { send(VTermKey.LEFT) }
    Key("↓", "Abajo", repeats = true) { send(VTermKey.DOWN) }
    Key("↑", "Arriba", repeats = true) { send(VTermKey.UP) }
    Key("→", "Derecha", repeats = true) { send(VTermKey.RIGHT) }
}

/** Actúa al soltar, para poder arrepentirse deslizando fuera. */
@Composable
private fun RowScope.ActionKey(label: String, description: String, weight: Float = 1f, onTap: () -> Unit) {
    val tap by rememberUpdatedState(onTap)
    KeyFace(
        label,
        MaterialTheme.colorScheme.secondaryContainer,
        MaterialTheme.colorScheme.onSecondaryContainer,
        Modifier
            .semantics {
                role = Role.Button
                contentDescription = description
                onClick { tap(); true }
            }
            .pointerInput(Unit) { detectTapGestures(onTap = { tap() }) },
        weight,
    )
}

/** Envía al tocar, sin esperar a soltar; con [repeats], sigue mientras se mantiene pulsada. */
@Composable
private fun RowScope.Key(label: String, description: String, repeats: Boolean = false, onPress: () -> Unit) {
    val press by rememberUpdatedState(onPress)
    var pressed by remember { mutableStateOf(false) }
    KeyFace(
        label,
        if (pressed) MaterialTheme.colorScheme.outline else MaterialTheme.colorScheme.surfaceVariant,
        MaterialTheme.colorScheme.onSurfaceVariant,
        Modifier
            .semantics {
                role = Role.Button
                contentDescription = description
                onClick { press(); true }
            }
            .pointerInput(repeats) {
                detectTapGestures(onPress = {
                    pressed = true
                    press()
                    try {
                        coroutineScope {
                            val repeating = launch {
                                delay(REPEAT_DELAY_MS)
                                while (repeats) {
                                    press()
                                    delay(REPEAT_INTERVAL_MS)
                                }
                            }
                            tryAwaitRelease()
                            repeating.cancel()
                        }
                    } finally {
                        pressed = false
                    }
                })
            },
    )
}

@Composable
private fun RowScope.StickyKey(label: String, state: StickyState, onChange: (StickyState) -> Unit) {
    val current by rememberUpdatedState(state)
    val change by rememberUpdatedState(onChange)
    val colors = MaterialTheme.colorScheme
    KeyFace(
        if (state == StickyState.LOCKED) "$label ●" else label,
        if (state == StickyState.OFF) colors.surfaceVariant else colors.primary,
        if (state == StickyState.OFF) colors.onSurfaceVariant else colors.onPrimary,
        Modifier
            .semantics {
                role = Role.Button
                contentDescription = label
                stateDescription = when (state) {
                    StickyState.OFF -> "Desactivado"
                    StickyState.ONCE -> "Activo para la siguiente tecla"
                    StickyState.LOCKED -> "Fijo"
                }
                onClick { change(current.tapped()); true }
            }
            .pointerInput(Unit) {
                detectTapGestures(
                    onTap = { change(current.tapped()) },
                    onLongPress = { change(StickyState.LOCKED) },
                )
            },
    )
}

@Composable
private fun RowScope.KeyFace(label: String, background: Color, content: Color, modifier: Modifier, weight: Float = 1f) {
    Box(
        Modifier.weight(weight).fillMaxHeight().clip(RoundedCornerShape(6.dp)).background(background).then(modifier),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, color = content, style = MaterialTheme.typography.labelLarge, maxLines = 1)
    }
}

private const val REPEAT_DELAY_MS = 400L
private const val REPEAT_INTERVAL_MS = 50L
