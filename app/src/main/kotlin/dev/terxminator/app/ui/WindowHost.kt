package dev.terxminator.app.ui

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
import androidx.compose.foundation.layout.fillMaxSize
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.terxminator.app.AppViewModel
import dev.terxminator.app.FractionRect
import dev.terxminator.app.TermlibBackend
import dev.terxminator.app.WindowContent
import dev.terxminator.app.WindowState
import dev.terxminator.app.WorkspaceArea
import dev.terxminator.app.focused
import dev.terxminator.session.SessionState
import dev.terxminator.session.TerminalSession
import dev.terxminator.session.ssh.files
import org.connectbot.terminal.Terminal

/** Las ventanas en cascada, la franja de minimizadas y la barra de teclas. */
@Composable
fun WindowHost(model: AppViewModel, modifier: Modifier = Modifier) {
    val all by model.workspace.windows.collectAsStateWithLifecycle()
    val sessions by model.sessions.collectAsStateWithLifecycle()
    val byId = sessions.associateBy { it.id }
    val windows = all.filter { it.content.sessionId in byId }
    val focused = windows.focused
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
            val area = WorkspaceArea(maxWidth.value.coerceAtLeast(1f), maxHeight.value.coerceAtLeast(1f))
            SideEffect { model.workspace.area = area }
            if (windows.none { !it.minimized }) {
                Text(
                    if (windows.isEmpty()) "Abre un perfil desde el menú ☰" else "Todas las ventanas están minimizadas",
                    Modifier.align(Alignment.Center),
                )
            }
            // Orden de composición fijo y zIndex para apilar: traer al frente no recrea nada.
            windows.filterNot { it.minimized }.sortedBy { it.id }.forEach { window ->
                key(window.id) {
                    Window(
                        window = window,
                        session = byId.getValue(window.content.sessionId),
                        model = model,
                        area = area,
                        focused = window.id == focused?.id,
                        hasKeyboard = window.id == keyboardOwner,
                        modifiers = modifiers,
                        modifier = Modifier.zIndex(windows.indexOf(window).toFloat()),
                    )
                }
            }
        }
        MinimizedStrip(windows.filter { it.minimized }, byId, onRestore = model.workspace::focus)
        val typing = focused?.content as? WindowContent.Terminal
        if (typing != null) {
            KeyBar((byId.getValue(typing.sessionId).backend as TermlibBackend).emulator, modifiers)
        }
    }
}

@Composable
private fun Window(
    window: WindowState,
    session: TerminalSession,
    model: AppViewModel,
    area: WorkspaceArea,
    focused: Boolean,
    hasKeyboard: Boolean,
    modifiers: StickyModifiers,
    modifier: Modifier,
) {
    val frame = if (window.maximized) FractionRect.FULL else area.fit(window.frame)
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(if (window.maximized) 0.dp else 8.dp)
    var resizing by remember { mutableStateOf(false) }
    val setFrame: (FractionRect) -> Unit = { model.workspace.setFrame(window.id, it) }

    Box(
        modifier
            .offset((area.width * frame.x).dp, (area.height * frame.y).dp)
            .size((area.width * frame.width).dp, (area.height * frame.height).dp)
            // Enfoca al tocar en cualquier parte, sin quitarle el gesto al contenido.
            .pointerInput(window.id) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    model.workspace.focus(window.id)
                }
            }
            .clip(shape)
            .background(colors.surface)
            .border(1.dp, if (focused) colors.primary else colors.outlineVariant, shape),
    ) {
        Column(Modifier.fillMaxSize().padding(1.dp)) {
            TitleBar(
                window,
                session,
                model,
                focused,
                rememberFrameDrag(window, area, frame, onDragging = { }, onFrame = setFrame) { start, dx, dy ->
                    start.copy(x = start.x + dx, y = start.y + dy)
                },
            )
            when (window.content) {
                is WindowContent.Terminal -> Terminal(
                    terminalEmulator = (session.backend as TermlibBackend).emulator,
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    keyboardEnabled = hasKeyboard,
                    modifierManager = modifiers,
                    // El servidor recibe un solo tamaño, al soltar.
                    resizeSuspended = resizing,
                )
                is WindowContent.Files -> FilesWindow(session, model, Modifier.weight(1f).fillMaxWidth())
            }
        }
        if (!window.maximized) {
            Box(
                Modifier
                    .align(Alignment.BottomEnd)
                    .size(32.dp)
                    .semantics { contentDescription = "Cambiar tamaño" }
                    .then(
                        rememberFrameDrag(window, area, frame, onDragging = { resizing = it }, onFrame = setFrame) { start, dx, dy ->
                            // Crece hasta el borde del área; sin este límite empujaría la ventana.
                            start.copy(
                                width = (start.width + dx).coerceAtMost(1f - start.x),
                                height = (start.height + dy).coerceAtMost(1f - start.y),
                            )
                        },
                    ),
                contentAlignment = Alignment.BottomEnd,
            ) {
                Text("◢", color = if (focused) colors.primary else colors.outline)
            }
        }
    }
}

/** Arrastre que transforma el marco inicial según lo recorrido, en fracciones del área. */
@Composable
private fun rememberFrameDrag(
    window: WindowState,
    area: WorkspaceArea,
    frame: FractionRect,
    onDragging: (Boolean) -> Unit,
    onFrame: (FractionRect) -> Unit,
    transform: (start: FractionRect, dx: Float, dy: Float) -> FractionRect,
): Modifier {
    val currentArea by rememberUpdatedState(area)
    val currentFrame by rememberUpdatedState(frame)
    val movable by rememberUpdatedState(!window.maximized)
    val dragging by rememberUpdatedState(onDragging)
    val change by rememberUpdatedState(onFrame)
    val apply by rememberUpdatedState(transform)
    return Modifier.pointerInput(window.id) {
        var start = FractionRect.FULL
        var total = Offset.Zero
        detectDragGestures(
            onDragStart = {
                start = currentFrame
                total = Offset.Zero
                if (movable) dragging(true)
            },
            onDragEnd = { dragging(false) },
            onDragCancel = { dragging(false) },
        ) { pointer, delta ->
            pointer.consume()
            total += delta
            if (movable) {
                change(apply(start, total.x.toDp().value / currentArea.width, total.y.toDp().value / currentArea.height))
            }
        }
    }
}

@Composable
private fun TitleBar(window: WindowState, session: TerminalSession, model: AppViewModel, focused: Boolean, modifier: Modifier) {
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
        WindowButton(if (window.maximized) "❐" else "□", if (window.maximized) "Restaurar" else "Maximizar") {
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

@Composable
private fun MinimizedStrip(windows: List<WindowState>, sessions: Map<Long, TerminalSession>, onRestore: (Long) -> Unit) {
    if (windows.isEmpty()) return
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(4.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        windows.sortedBy { it.id }.forEach { window ->
            key(window.id) {
                Box(Modifier.clip(RoundedCornerShape(8.dp)).background(MaterialTheme.colorScheme.surfaceVariant)) {
                    val title = window.title(sessions.getValue(window.content.sessionId))
                    WindowButton(title, "Restaurar $title") { onRestore(window.id) }
                }
            }
        }
    }
}

private fun WindowState.title(session: TerminalSession) = when (content) {
    is WindowContent.Terminal -> "${session.id} · ${session.title}"
    is WindowContent.Files -> "Archivos · ${session.id} · ${session.title}"
}
