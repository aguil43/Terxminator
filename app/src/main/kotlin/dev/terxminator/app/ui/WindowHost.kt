package dev.terxminator.app.ui

import android.content.res.Configuration
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.terxminator.app.AppViewModel
import dev.terxminator.app.FractionRect
import dev.terxminator.app.TermlibBackend
import dev.terxminator.app.Tile
import dev.terxminator.app.WindowContent
import dev.terxminator.app.WindowState
import dev.terxminator.app.Workspace
import dev.terxminator.session.SessionState
import dev.terxminator.session.TerminalSession
import dev.terxminator.session.ssh.files
import org.connectbot.terminal.Terminal

/** Espacio entre ventanas, y lo que se puede tocar de cada separación. */
private val GAP = 6.dp
private val DIVIDER_TOUCH = 24.dp

/** Las ventanas en mosaico, la franja de las que no se ven y la barra de teclas. */
@Composable
fun WindowHost(model: AppViewModel, modifier: Modifier = Modifier) {
    val workspace = model.workspace
    val all by workspace.layout.collectAsStateWithLifecycle()
    val sessions by model.sessions.collectAsStateWithLifecycle()
    val byId = sessions.associateBy { it.id }
    val layout = all.retain { it.content.sessionId in byId }
    // Según la pantalla y no el área: con el teclado abierto, el área cambia de proporción.
    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    val sideBySide = landscape != layout.flipped
    val tiles = layout.tiles(sideBySide)
    val focused = layout.focused
    val modifiers = remember { StickyModifiers() }

    // termlib abre el teclado en cuanto un terminal lo tiene activo, y eso encoge el área. Solo
    // cambia de ventana al levantar el dedo, para que no ocurra a mitad de un arrastre.
    var touching by remember { mutableStateOf(false) }
    var keyboardOwner by remember { mutableStateOf<Long?>(null) }
    LaunchedEffect(focused?.id, touching) {
        if (!touching && keyboardOwner != focused?.id) {
            modifiers.release()
            keyboardOwner = focused?.id
        }
    }
    var resizing by remember { mutableStateOf(false) }
    var dropTarget by remember { mutableStateOf<Long?>(null) }

    Column(modifier) {
        BoxWithConstraints(
            Modifier.weight(1f).fillMaxWidth().pointerInput(Unit) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    touching = true
                    try {
                        do {
                            val event = awaitPointerEvent(PointerEventPass.Final)
                        } while (event.changes.any { it.pressed })
                    } finally {
                        touching = false
                    }
                }
            },
        ) {
            val area = DpSize(maxWidth, maxHeight)
            if (tiles.isEmpty()) {
                Text(
                    if (layout.windows.isEmpty()) "Abre un perfil desde el menú ☰" else "Todas las ventanas están minimizadas",
                    Modifier.align(Alignment.Center),
                )
            }
            // Orden de composición fijo: cambiar de sitio una ventana no la recrea.
            tiles.sortedBy { it.window.id }.forEach { tile ->
                val id = tile.window.id
                key(id) {
                    val drag = rememberDrag(
                        area,
                        enabled = tiles.size > 1,
                        onMove = { _, _, position ->
                            val x = tile.frame.x + position.x / area.width.value
                            val y = tile.frame.y + position.y / area.height.value
                            dropTarget = tiles.firstOrNull { it.frame.contains(x, y) }?.window?.id?.takeIf { it != id }
                        },
                        onEnd = { completed ->
                            dropTarget?.let { if (completed) workspace.swap(id, it) }
                            dropTarget = null
                        },
                    )
                    Window(
                        window = tile.window,
                        session = byId.getValue(tile.window.content.sessionId),
                        model = model,
                        maximized = layout.maximized,
                        highlighted = id == focused?.id || id == dropTarget,
                        dropTarget = id == dropTarget,
                        hasKeyboard = id == keyboardOwner,
                        resizing = resizing,
                        modifiers = modifiers,
                        titleDrag = drag,
                        modifier = Modifier
                            .offset(area.width * tile.frame.x, area.height * tile.frame.y)
                            .size(area.width * tile.frame.width, area.height * tile.frame.height)
                            .padding(if (tiles.size > 1) GAP / 2 else 0.dp),
                    )
                }
            }
            if (tiles.size > 1) Dividers(tiles, sideBySide, area, workspace, onResizing = { resizing = it })
        }
        val shown = tiles.mapTo(HashSet()) { it.window.id }
        HiddenStrip(layout.windows.filterNot { it.id in shown }, byId, onShow = workspace::focus)
        val typing = focused?.content as? WindowContent.Terminal
        if (typing != null) {
            KeyBar((byId.getValue(typing.sessionId).backend as TermlibBackend).emulator, modifiers)
        }
    }
}

/** Separaciones que se arrastran: principal/pila y entre las ventanas de la pila. */
@Composable
private fun Dividers(tiles: List<Tile>, sideBySide: Boolean, area: DpSize, workspace: Workspace, onResizing: (Boolean) -> Unit) {
    val main = tiles.first().frame
    val ratio = if (sideBySide) main.width else main.height
    Divider(
        frame = if (sideBySide) FractionRect(ratio, 0f, 0f, 1f) else FractionRect(0f, ratio, 1f, 0f),
        vertical = sideBySide,
        area = area,
        value = ratio,
        onValue = workspace::setMainRatio,
        onResizing = onResizing,
    )
    tiles.drop(1).zipWithNext { first, second ->
        key(first.window.id, second.window.id) {
            Divider(
                frame = if (sideBySide) second.frame.copy(height = 0f) else second.frame.copy(width = 0f),
                vertical = !sideBySide,
                area = area,
                value = if (sideBySide) first.frame.height else first.frame.width,
                onValue = { workspace.setStackShare(first.window.id, second.window.id, it) },
                onResizing = onResizing,
            )
        }
    }
}

/** [vertical]: la línea es vertical y se arrastra en horizontal. [value] crece hacia la derecha o abajo. */
@Composable
private fun Divider(
    frame: FractionRect,
    vertical: Boolean,
    area: DpSize,
    value: Float,
    onValue: (Float) -> Unit,
    onResizing: (Boolean) -> Unit,
) {
    val current by rememberUpdatedState(value)
    var start by remember { mutableFloatStateOf(0f) }
    var active by remember { mutableStateOf(false) }
    // Si desaparece durante el arrastre (se cierra una ventana), no llega ningún final de gesto.
    DisposableEffect(Unit) { onDispose { if (active) onResizing(false) } }
    val x = area.width * frame.x
    val y = area.height * frame.y
    val drag = rememberDrag(
        area,
        enabled = true,
        onStart = {
            start = current
            active = true
            onResizing(true)
        },
        onMove = { dx, dy, _ -> onValue(start + if (vertical) dx else dy) },
        onEnd = {
            active = false
            onResizing(false)
        },
    )
    Box(
        Modifier
            .offset(if (vertical) x - DIVIDER_TOUCH / 2 else x, if (vertical) y else y - DIVIDER_TOUCH / 2)
            .size(
                if (vertical) DIVIDER_TOUCH else area.width * frame.width,
                if (vertical) area.height * frame.height else DIVIDER_TOUCH,
            )
            .semantics { contentDescription = "Separación entre ventanas" }
            .then(drag),
        contentAlignment = Alignment.Center,
    ) {
        val color = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline
        Box(
            Modifier
                .size(if (vertical) 4.dp else 48.dp, if (vertical) 48.dp else 4.dp)
                .background(color, RoundedCornerShape(2.dp)),
        )
    }
}

@Composable
private fun Window(
    window: WindowState,
    session: TerminalSession,
    model: AppViewModel,
    maximized: Boolean,
    highlighted: Boolean,
    dropTarget: Boolean,
    hasKeyboard: Boolean,
    resizing: Boolean,
    modifiers: StickyModifiers,
    titleDrag: Modifier,
    modifier: Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(4.dp)
    val border = when {
        dropTarget -> colors.tertiary
        highlighted -> colors.primary
        else -> colors.outlineVariant
    }
    Column(
        modifier
            // Enfoca al tocar en cualquier parte, sin quitarle el gesto al contenido.
            .pointerInput(window.id) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    model.workspace.focus(window.id)
                }
            }
            .clip(shape)
            .background(colors.surface)
            .border(if (dropTarget) 3.dp else 1.dp, border, shape)
            .padding(1.dp),
    ) {
        TitleBar(window, session, model, maximized, highlighted, titleDrag)
        when (window.content) {
            is WindowContent.Terminal -> Terminal(
                terminalEmulator = (session.backend as TermlibBackend).emulator,
                modifier = Modifier.weight(1f).fillMaxWidth().clipToBounds(),
                keyboardEnabled = hasKeyboard,
                modifierManager = modifiers,
                // El servidor recibe un solo tamaño, al soltar la separación.
                resizeSuspended = resizing,
            )
            is WindowContent.Files -> FilesWindow(session, model, Modifier.weight(1f).fillMaxWidth())
        }
    }
}

/**
 * Arrastre medido en fracciones del área desde su inicio. [onMove] recibe además la posición del dedo,
 * en dp, dentro del elemento. [onEnd] indica si terminó al soltar o se canceló.
 */
@Composable
private fun rememberDrag(
    area: DpSize,
    enabled: Boolean,
    onStart: () -> Unit = { },
    onMove: (dx: Float, dy: Float, position: Offset) -> Unit,
    onEnd: (completed: Boolean) -> Unit,
): Modifier {
    val currentArea by rememberUpdatedState(area)
    val started by rememberUpdatedState(onStart)
    val moved by rememberUpdatedState(onMove)
    val ended by rememberUpdatedState(onEnd)
    if (!enabled) return Modifier
    return Modifier.pointerInput(Unit) {
        // Respecto a la pantalla: una separación se mueve con el dedo.
        var total = Offset.Zero
        detectDragGestures(
            onDragStart = {
                total = Offset.Zero
                started()
            },
            onDragEnd = { ended(true) },
            onDragCancel = { ended(false) },
        ) { pointer, delta ->
            pointer.consume()
            total += delta
            moved(
                total.x.toDp() / currentArea.width,
                total.y.toDp() / currentArea.height,
                Offset(pointer.position.x.toDp().value, pointer.position.y.toDp().value),
            )
        }
    }
}

@Composable
private fun TitleBar(window: WindowState, session: TerminalSession, model: AppViewModel, maximized: Boolean, focused: Boolean, modifier: Modifier) {
    val state by session.state.collectAsStateWithLifecycle()
    val colors = MaterialTheme.colorScheme
    val isTerminal = window.content is WindowContent.Terminal
    Row(
        Modifier
            .fillMaxWidth()
            .height(40.dp)
            .background(if (focused) colors.secondaryContainer else colors.surfaceVariant)
            .then(modifier)
            .pointerInput(window.id) {
                detectTapGestures(onDoubleTap = { model.workspace.toggleMaximized(window.id) })
            }
            .padding(start = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(window.title(session), style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(state.describe(), style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (isTerminal && (state is SessionState.Failed || state is SessionState.Ended)) {
            WindowButton("Reconectar", "Reconectar") { session.reconnect() }
        }
        if (isTerminal && state is SessionState.Online && session.files != null) {
            WindowButton("Archivos", "Abrir archivos") { model.showFiles(session) }
        }
        WindowButton("—", "Minimizar") { model.workspace.minimize(window.id) }
        WindowButton(if (maximized) "❐" else "□", if (maximized) "Volver al mosaico" else "Maximizar") {
            model.workspace.toggleMaximized(window.id)
        }
        WindowButton("✕", if (isTerminal) "Cerrar sesión" else "Cerrar archivos") { model.closeWindow(window, session) }
    }
}

/** Como las teclas de la barra: pointerInput en lugar de un botón, para no quitar el foco al terminal. */
@Composable
private fun WindowButton(label: String, description: String, onTap: () -> Unit) {
    val tap by rememberUpdatedState(onTap)
    Box(
        Modifier
            .height(40.dp)
            .semantics {
                role = Role.Button
                contentDescription = description
                onClick { tap(); true }
            }
            .pointerInput(Unit) { detectTapGestures(onTap = { tap() }) }
            .padding(horizontal = 14.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, style = MaterialTheme.typography.labelLarge, maxLines = 1)
    }
}

@Composable
private fun FilesWindow(session: TerminalSession, model: AppViewModel, modifier: Modifier) {
    val files by model.files.collectAsStateWithLifecycle()
    val state by session.state.collectAsStateWithLifecycle()
    val content = files[session.id]
    // La ventana puede sobrevivir a la pantalla que cargó su contenido: lo vuelve a pedir.
    val missing = content == null && state is SessionState.Online
    LaunchedEffect(missing) { if (missing) model.loadFiles(session) }
    if (content != null) {
        FilesPane(content, session, model, modifier)
    } else {
        Box(modifier, contentAlignment = Alignment.Center) { Text("Esperando a la conexión…") }
    }
}

/** Las que no se ven: minimizadas, o tapadas por la maximizada. */
@Composable
private fun HiddenStrip(windows: List<WindowState>, sessions: Map<Long, TerminalSession>, onShow: (Long) -> Unit) {
    if (windows.isEmpty()) return
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(4.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        windows.forEach { window ->
            key(window.id) {
                Box(Modifier.clip(RoundedCornerShape(8.dp)).background(MaterialTheme.colorScheme.surfaceVariant)) {
                    val title = window.title(sessions.getValue(window.content.sessionId))
                    WindowButton(title, "Mostrar $title") { onShow(window.id) }
                }
            }
        }
    }
}

private fun WindowState.title(session: TerminalSession) = when (content) {
    is WindowContent.Terminal -> "${session.id} · ${session.title}"
    is WindowContent.Files -> "Archivos · ${session.id} · ${session.title}"
}
