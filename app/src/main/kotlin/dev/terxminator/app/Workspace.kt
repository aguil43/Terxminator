package dev.terxminator.app

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.concurrent.atomic.AtomicLong

sealed interface WindowContent {
    val sessionId: Long

    data class Terminal(override val sessionId: Long) : WindowContent
    data class Files(override val sessionId: Long) : WindowContent
}

/** Posición y tamaño como fracción del área (0..1), para conservar la disposición al girar. */
data class FractionRect(val x: Float, val y: Float, val width: Float, val height: Float) {
    /** Dentro del área y sin bajar del mínimo, salvo que el área sea aún menor. */
    fun fitted(minWidth: Float, minHeight: Float): FractionRect {
        val w = width.coerceIn(minWidth.coerceIn(0f, 1f), 1f)
        val h = height.coerceIn(minHeight.coerceIn(0f, 1f), 1f)
        return FractionRect(x.coerceIn(0f, 1f - w), y.coerceIn(0f, 1f - h), w, h)
    }

    companion object { val FULL = FractionRect(0f, 0f, 1f, 1f) }
}

/** Tamaño en dp del área donde se dibujan las ventanas. */
data class WorkspaceArea(val width: Float, val height: Float) {
    fun fit(frame: FractionRect) = frame.fitted(MIN_WIDTH / width, MIN_HEIGHT / height)

    private companion object {
        /** Unas 40x10 celdas con la barra de título. */
        const val MIN_WIDTH = 320f
        const val MIN_HEIGHT = 200f
    }
}

data class WindowState(
    val id: Long,
    val content: WindowContent,
    val frame: FractionRect,
    val minimized: Boolean = false,
    val maximized: Boolean = false,
)

/** La ventana enfocada es la visible que está más arriba. */
val List<WindowState>.focused: WindowState? get() = lastOrNull { !it.minimized }

/**
 * Disposición de las ventanas. Tiene alcance de proceso, como las sesiones, así que sobrevive al giro.
 * El orden de la lista es el de apilado: la última está encima.
 */
class Workspace {
    private val nextId = AtomicLong(1)
    private val _windows = MutableStateFlow<List<WindowState>>(emptyList())
    val windows: StateFlow<List<WindowState>> = _windows.asStateFlow()

    /** Lo actualiza la interfaz; decide el tamaño de las ventanas nuevas. */
    @Volatile var area = WorkspaceArea(1280f, 720f)

    /** Abre la ventana, o trae al frente la que ya muestra lo mismo. */
    fun open(content: WindowContent) = _windows.update { list ->
        val existing = list.firstOrNull { it.content == content }
        if (existing != null) list.toFront(existing.id) else list + newWindow(content, list.size)
    }

    /** Trae al frente y, si estaba minimizada, la restaura. */
    fun focus(id: Long) = _windows.update { if (it.focused?.id == id) it else it.toFront(id) }

    fun minimize(id: Long) = change(id) { it.copy(minimized = true) }

    fun toggleMaximized(id: Long) = change(id) { it.copy(maximized = !it.maximized) }

    /** Mueve o redimensiona. */
    fun setFrame(id: Long, frame: FractionRect) = change(id) { it.copy(frame = area.fit(frame)) }

    fun close(id: Long) = _windows.update { list -> list.filterNot { it.id == id } }

    fun closeSession(sessionId: Long) =
        _windows.update { list -> list.filterNot { it.content.sessionId == sessionId } }

    private fun newWindow(content: WindowContent, count: Int): WindowState {
        val area = area
        val step = CASCADE_STEP * (count % CASCADE_LENGTH)
        val (width, height) = when (content) {
            is WindowContent.Terminal -> 0.7f to 0.75f
            is WindowContent.Files -> 0.4f to 0.85f
        }
        val frame = FractionRect(step / area.width, step / area.height, width, height)
        val narrow = area.width < WIDE_DP || area.width < area.height
        return WindowState(nextId.getAndIncrement(), content, area.fit(frame), maximized = narrow)
    }

    private fun change(id: Long, transform: (WindowState) -> WindowState) =
        _windows.update { list -> list.map { if (it.id == id) transform(it) else it } }

    private fun List<WindowState>.toFront(id: Long): List<WindowState> {
        val window = firstOrNull { it.id == id } ?: return this
        return filterNot { it.id == id } + window.copy(minimized = false)
    }

    companion object {
        /** Por debajo de este ancho, o en vertical, las ventanas se abren maximizadas. */
        private const val WIDE_DP = 600f
        private const val CASCADE_STEP = 32f
        private const val CASCADE_LENGTH = 6
    }
}
