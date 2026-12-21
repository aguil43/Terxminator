package dev.terxminator.app.ui

import android.content.res.Configuration
import android.view.WindowManager
import androidx.activity.compose.LocalActivity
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
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.isImeVisible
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
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.terxminator.app.AppViewModel
import dev.terxminator.app.Diagnostics
import dev.terxminator.app.FractionRect
import dev.terxminator.app.InputTrace
import dev.terxminator.app.KeyboardPolicy
import dev.terxminator.app.describeKeyboards
import dev.terxminator.app.isPhysicalKeyboard
import dev.terxminator.app.imeEchoes
import dev.terxminator.app.TermlibBackend
import dev.terxminator.app.Tile
import dev.terxminator.app.TilingLayout
import dev.terxminator.app.WindowContent
import dev.terxminator.app.WindowState
import dev.terxminator.app.Workspace
import dev.terxminator.session.SessionState
import dev.terxminator.session.TerminalSession
import dev.terxminator.session.files
import kotlinx.coroutines.delay
import org.connectbot.terminal.Terminal

/** Espacio entre ventanas, y lo que se puede tocar de cada separación. */
private val GAP = 6.dp
private val DIVIDER_TOUCH = 24.dp

private const val IME_SETTLE_MS = 500L
private const val FOCUS_ATTEMPTS = 10

/** Las ventanas en mosaico, la franja de las que no se ven y la barra inferior. */
@Composable
fun WindowHost(model: AppViewModel, onMenu: () -> Unit, modifier: Modifier = Modifier) {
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
    val modifiers = remember { StickyModifiers(imeEchoes::onInputProcessed) }

    // termlib abre el teclado en cuanto un terminal lo tiene activo, y eso encoge el área. Solo
    // cambia de ventana al levantar el dedo, para que no ocurra a mitad de un arrastre.
    var touching by remember { mutableStateOf(false) }
    var keyboardOwner by remember { mutableStateOf<Long?>(null) }
    LaunchedEffect(focused?.id, touching) {
        if (!touching && keyboardOwner != focused?.id) {
            modifiers.release()
            keyboardOwner = focused?.id
            Diagnostics.log("Teclado en la ventana ${focused?.id}")
        }
    }
    var resizing by remember { mutableStateOf(false) }
    var openedByHand by remember { mutableStateOf(false) }
    val keyboard = rememberKeyboardPolicy(model.avoidScreenKeyboard, openedByHand, onClosed = { openedByHand = false })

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
                    if (layout.windows.isEmpty()) "Abre un terminal desde el menú ☰" else "Todas las ventanas están minimizadas",
                    Modifier.align(Alignment.Center),
                )
            }
            // Orden de composición fijo: cambiar de sitio una ventana no la recrea.
            tiles.sortedBy { it.window.id }.forEach { tile ->
                val id = tile.window.id
                key(id) {
                    Window(
                        window = tile.window,
                        session = byId.getValue(tile.window.content.sessionId),
                        model = model,
                        // Con una sola ventana a la vista no hay nada que distinguir.
                        highlighted = id == focused?.id && tiles.size > 1,
                        hasKeyboard = id == keyboardOwner,
                        showOnScreenKeyboard = keyboard.showOnScreen,
                        resizing = resizing,
                        modifiers = modifiers,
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
        val session = focused?.let { byId.getValue(it.content.sessionId) }
        BottomBar(
            onMenu = onMenu,
            onPaste = session?.takeIf { focused.content is WindowContent.Terminal }?.let { { model.pasteClipboard(it) } },
            sendKey = (session?.backend as? TermlibBackend)?.emulator
                ?.takeIf { focused.content is WindowContent.Terminal }
                ?.let { emulator -> emulator::dispatchKey },
            modifiers = modifiers,
            title = session?.let { focused.title(it) }.orEmpty(),
            actions = if (session == null) emptyList() else windowActions(focused, session, layout, model),
            onKeyboard = if (keyboard.onDemand) ({ openedByHand = !openedByHand }) else null,
        )
    }
}

/** [onClosed]: el usuario cerró el teclado en pantalla, así que abrirlo a mano ya no cuenta. */
@OptIn(ExperimentalLayoutApi::class) // isImeVisible
@Composable
private fun rememberKeyboardPolicy(avoid: Boolean, openedByHand: Boolean, onClosed: () -> Unit): KeyboardPolicy {
    val configuration = LocalConfiguration.current
    val physical = isPhysicalKeyboard(configuration.keyboard, configuration.hardKeyboardHidden)
    val policy = KeyboardPolicy(avoid, physical, openedByHand)
    LaunchedEffect(physical) { Diagnostics.log("Teclado físico: $physical (${describeKeyboards(configuration)})") }

    val visible = WindowInsets.isImeVisible
    val closed by rememberUpdatedState(onClosed)
    var seen by remember { mutableStateOf(false) }
    LaunchedEffect(visible) {
        if (visible) {
            seen = true
        } else if (seen) {
            delay(IME_SETTLE_MS) // al cambiar de ventana se cierra y se vuelve a abrir
            seen = false
            closed()
        }
    }

    // Al abrir la pantalla, Android también puede mostrarlo por su cuenta si hay un editor enfocado.
    val window = LocalActivity.current?.window
    LaunchedEffect(window, policy.onDemand) {
        val state = if (policy.onDemand) {
            WindowManager.LayoutParams.SOFT_INPUT_STATE_HIDDEN
        } else {
            WindowManager.LayoutParams.SOFT_INPUT_STATE_UNSPECIFIED
        }
        @Suppress("DEPRECATION") // ADJUST_RESIZE: el mismo valor que en el manifiesto
        window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE or state)
    }
    return policy
}

private fun windowActions(window: WindowState, session: TerminalSession, layout: TilingLayout, model: AppViewModel) = buildList {
    val workspace = model.workspace
    val isTerminal = window.content is WindowContent.Terminal
    if (isTerminal && session.files != null) add(BarAction("Archivos") { model.showFiles(session) })
    if (layout.visible.size > 1) {
        if (!layout.maximized && layout.visible.first().id != window.id) {
            add(BarAction("Principal") { workspace.makeMain(window.id) })
        }
        add(BarAction(if (layout.maximized) "Mosaico" else "Maximizar") { workspace.toggleMaximized(window.id) })
    }
    add(BarAction("Minimizar") { workspace.minimize(window.id) })
    add(BarAction(if (isTerminal) "Cerrar sesión" else "Cerrar") { model.closeWindow(window, session) })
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
    // El gesto dura más que una recomposición: debe ver siempre los valores actuales.
    val current by rememberUpdatedState(value)
    val currentArea by rememberUpdatedState(area)
    val isVertical by rememberUpdatedState(vertical)
    val moved by rememberUpdatedState(onValue)
    val resizing by rememberUpdatedState(onResizing)
    var start by remember { mutableFloatStateOf(0f) }
    var active by remember { mutableStateOf(false) }
    // Si desaparece durante el arrastre (se cierra una ventana), no llega ningún final de gesto.
    DisposableEffect(Unit) { onDispose { if (active) onResizing(false) } }
    val x = area.width * frame.x
    val y = area.height * frame.y
    Box(
        Modifier
            .offset(if (vertical) x - DIVIDER_TOUCH / 2 else x, if (vertical) y else y - DIVIDER_TOUCH / 2)
            .size(
                if (vertical) DIVIDER_TOUCH else area.width * frame.width,
                if (vertical) area.height * frame.height else DIVIDER_TOUCH,
            )
            .semantics { contentDescription = "Separación entre ventanas" }
            .dragFractions(
                area = { currentArea },
                onStart = {
                    start = current
                    active = true
                    resizing(true)
                },
                onMove = { dx, dy -> moved(start + if (isVertical) dx else dy) },
                onEnd = {
                    active = false
                    resizing(false)
                },
            ),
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
    highlighted: Boolean,
    hasKeyboard: Boolean,
    showOnScreenKeyboard: Boolean,
    resizing: Boolean,
    modifiers: StickyModifiers,
    modifier: Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(4.dp)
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
            .border(1.dp, if (highlighted) colors.primary else colors.outlineVariant, shape)
            .padding(1.dp),
    ) {
        when (window.content) {
            is WindowContent.Terminal -> Box(Modifier.weight(1f).fillMaxWidth()) {
                val backend = session.backend as TermlibBackend
                val focus = remember { FocusRequester() }
                DisposableEffect(session.id) { onDispose { model.selectionGone(session.id) } }
                // termlib solo toma el foco al mostrar el teclado o al tocar: sin él, las teclas físicas
                // no llegarían a una ventana recién abierta o elegida con un atajo.
                LaunchedEffect(hasKeyboard) {
                    if (!hasKeyboard || showOnScreenKeyboard) return@LaunchedEffect
                    repeat(FOCUS_ATTEMPTS) {
                        withFrameNanos { } // el editor necesita tamaño para aceptar el foco
                        if (focus.requestFocus()) return@LaunchedEffect
                    }
                    Diagnostics.log("La ventana ${window.id} no pudo tomar el foco")
                }
                Terminal(
                    terminalEmulator = backend.emulator,
                    modifier = Modifier
                        .fillMaxSize()
                        .clipToBounds()
                        .programScroll(
                            target = { backend.modes.scrollTarget() },
                            grid = { backend.emulator.dimensions.let { IntSize(it.columns, it.rows) } },
                            onStep = backend::scrollStep,
                        ),
                    keyboardEnabled = hasKeyboard,
                    showSoftKeyboard = showOnScreenKeyboard,
                    focusRequester = focus,
                    modifierManager = modifiers,
                    onInterceptKey = {
                        InputTrace.terminal(it.nativeKeyEvent)
                        imeEchoes.isEcho(it.nativeKeyEvent).also { echo -> if (echo) InputTrace.discarded() }
                    },
                    // El servidor recibe un solo tamaño, al soltar la separación.
                    resizeSuspended = resizing,
                    // «Pegar» en el menú de la selección y desde el teclado en pantalla.
                    onPasteRequest = { model.pasteClipboard(session) },
                    onSelectionControllerAvailable = { model.selectionAvailable(session.id, it) },
                )
                ConnectionNotice(session, Modifier.align(Alignment.TopCenter))
            }
            is WindowContent.Files -> FilesWindow(session, model, Modifier.weight(1f).fillMaxWidth())
        }
    }
}

/** Aparece sobre el terminal solo mientras no hay conexión. */
@Composable
private fun ConnectionNotice(session: TerminalSession, modifier: Modifier) {
    val state by session.state.collectAsStateWithLifecycle()
    if (state is SessionState.Online) return
    val colors = MaterialTheme.colorScheme
    val failed = state is SessionState.Failed
    Row(
        modifier.fillMaxWidth().background(if (failed) colors.errorContainer else colors.secondaryContainer).padding(start = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            "${session.title}: ${state.describe()}",
            Modifier.weight(1f).padding(vertical = 8.dp),
            color = if (failed) colors.onErrorContainer else colors.onSecondaryContainer,
            style = MaterialTheme.typography.labelLarge,
        )
        if (failed) WindowButton("Reconectar", "Reconectar") { session.reconnect() }
    }
}

/** Arrastre medido en fracciones de [area] desde su inicio. */
private fun Modifier.dragFractions(
    area: () -> DpSize,
    onStart: () -> Unit,
    onMove: (dx: Float, dy: Float) -> Unit,
    onEnd: () -> Unit,
): Modifier = pointerInput(Unit) {
    var total = Offset.Zero
    detectDragGestures(
        onDragStart = {
            total = Offset.Zero
            onStart()
        },
        onDragEnd = onEnd,
        onDragCancel = onEnd,
    ) { pointer, delta ->
        pointer.consume()
        total += delta
        onMove(total.x.toDp() / area().width, total.y.toDp() / area().height)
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
