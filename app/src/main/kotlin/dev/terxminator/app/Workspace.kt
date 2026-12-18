package dev.terxminator.app

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.updateAndGet
import java.util.concurrent.atomic.AtomicLong

sealed interface WindowContent {
    val sessionId: Long

    data class Terminal(override val sessionId: Long) : WindowContent
    data class Files(override val sessionId: Long) : WindowContent
}

data class WindowState(
    val id: Long,
    val content: WindowContent,
    val minimized: Boolean = false,
    /** Parte que le toca en la pila, relativa a las demás. */
    val weight: Float = 1f,
)

/** Posición y tamaño como fracción del área (0..1). */
data class FractionRect(val x: Float, val y: Float, val width: Float, val height: Float) {
    companion object { val FULL = FractionRect(0f, 0f, 1f, 1f) }
}

data class Tile(val window: WindowState, val frame: FractionRect)

/**
 * Mosaico al estilo de MonadTall de qtile: la primera ventana visible es la principal y las demás se
 * reparten una pila. Con [maximized] solo se ve la enfocada, como en el modo Max.
 */
data class TilingLayout(
    val windows: List<WindowState> = emptyList(),
    val focusedId: Long? = null,
    val maximized: Boolean = false,
    /** Al contrario de lo habitual en esa orientación, como pasar de MonadTall a MonadWide. */
    val flipped: Boolean = false,
    val mainRatio: Float = 0.5f,
) {
    val visible: List<WindowState> get() = windows.filterNot { it.minimized }
    val focused: WindowState? get() = visible.firstOrNull { it.id == focusedId }

    /** Sin las ventanas que no cumplen [keep]; el foco pasa a la vecina si hace falta. */
    fun retain(keep: (WindowState) -> Boolean) = copy(windows = windows.filter(keep)).refocused(this)

    /**
     * [sideBySide]: principal a la izquierda y pila a la derecha (horizontal). Si no, principal arriba
     * y pila debajo (vertical).
     */
    fun tiles(sideBySide: Boolean): List<Tile> {
        val visible = visible
        if (visible.isEmpty()) return emptyList()
        if (maximized) return listOfNotNull(focused?.let { Tile(it, FractionRect.FULL) })
        if (visible.size == 1) return listOf(Tile(visible[0], FractionRect.FULL))

        val stack = visible.drop(1)
        val total = stack.sumOf { it.weight.toDouble() }.toFloat()
        var offset = 0f
        val stacked = stack.map { window ->
            val share = window.weight / total
            val frame = if (sideBySide) {
                FractionRect(mainRatio, offset, 1f - mainRatio, share)
            } else {
                FractionRect(offset, mainRatio, share, 1f - mainRatio)
            }
            offset += share
            Tile(window, frame)
        }
        val main = if (sideBySide) FractionRect(0f, 0f, mainRatio, 1f) else FractionRect(0f, 0f, 1f, mainRatio)
        return listOf(Tile(visible[0], main)) + stacked
    }

    /** Si la enfocada ya no se ve, enfoca la que ocupa su lugar respecto a [before]. */
    internal fun refocused(before: TilingLayout): TilingLayout {
        if (focused != null) return this
        val position = before.visible.indexOfFirst { it.id == before.focusedId }
        val visible = visible
        return copy(focusedId = visible.getOrNull(position.coerceIn(0, maxOf(0, visible.lastIndex)))?.id)
    }
}

/** Dueño de la disposición. Tiene alcance de proceso, como las sesiones, así que sobrevive al giro. */
class Workspace {
    private val nextId = AtomicLong(1)
    private val _layout = MutableStateFlow(TilingLayout())
    val layout: StateFlow<TilingLayout> = _layout.asStateFlow()

    /** Abre la ventana a continuación de la enfocada, o enfoca la que ya muestra lo mismo. */
    fun open(content: WindowContent) {
        val id = nextId.getAndIncrement()
        _layout.update { layout ->
            val existing = layout.windows.firstOrNull { it.content == content }
            if (existing != null) return@update layout.withFocus(existing.id)
            val position = layout.windows.indexOfFirst { it.id == layout.focusedId } + 1
            val at = if (position == 0) layout.windows.size else position
            val window = WindowState(id, content)
            layout.copy(windows = layout.windows.take(at) + window + layout.windows.drop(at), focusedId = id)
        }
    }

    /** Enfoca sin cambiar el orden y, si estaba minimizada, la restaura en su sitio. */
    fun focus(id: Long) = _layout.update { it.withFocus(id) }

    fun minimize(id: Long) = _layout.update { layout ->
        layout.change(id) { it.copy(minimized = true) }.refocused(layout)
    }

    /** Alterna entre el mosaico y ver solo esta ventana. */
    fun toggleMaximized(id: Long) = _layout.update { it.withFocus(id).copy(maximized = !it.maximized) }

    /** Rota entre mosaico, mosaico girado y maximizada. Devuelve el nombre de la nueva. */
    fun nextArrangement(): String {
        val next = _layout.updateAndGet {
            when {
                it.maximized -> it.copy(maximized = false, flipped = false)
                it.flipped -> it.copy(maximized = true)
                else -> it.copy(flipped = true)
            }
        }
        return when {
            next.maximized -> "Maximizada"
            next.flipped -> "Mosaico girado"
            else -> "Mosaico"
        }
    }

    /** Enfoca la visible que está [step] puestos más allá, dando la vuelta al llegar al final. */
    fun focusNeighbor(step: Int) = _layout.update { layout ->
        val visible = layout.visible
        if (visible.isEmpty()) return@update layout
        val current = visible.indexOfFirst { it.id == layout.focusedId }
        layout.copy(focusedId = visible[(current + step).mod(visible.size)].id)
    }

    /** Intercambia la ventana con la principal. */
    fun makeMain(id: Long) {
        _layout.value.visible.firstOrNull()?.let { swap(id, it.id) }
    }

    /** Intercambia el sitio de dos ventanas. */
    fun swap(a: Long, b: Long) = _layout.update { layout ->
        val first = layout.windows.firstOrNull { it.id == a } ?: return@update layout
        val second = layout.windows.firstOrNull { it.id == b } ?: return@update layout
        layout.copy(
            windows = layout.windows.map {
                when (it.id) {
                    // El tamaño es del sitio, no de la ventana.
                    a -> second.copy(weight = first.weight)
                    b -> first.copy(weight = second.weight)
                    else -> it
                }
            },
        )
    }

    fun setMainRatio(ratio: Float) =
        _layout.update { it.copy(mainRatio = ratio.coerceIn(MIN_SHARE, 1f - MIN_SHARE)) }

    /**
     * Mueve la separación entre dos ventanas seguidas de la pila, sin afectar a las demás. [share] es
     * la parte de la pila que pasa a ocupar la primera.
     */
    fun setStackShare(first: Long, second: Long, share: Float) = _layout.update { layout ->
        val stack = layout.visible.drop(1)
        val a = stack.firstOrNull { it.id == first } ?: return@update layout
        val b = stack.firstOrNull { it.id == second } ?: return@update layout
        val total = stack.sumOf { it.weight.toDouble() }.toFloat()
        val pair = a.weight + b.weight
        val least = minOf(MIN_SHARE * total, pair / 2)
        val weight = (share * total).coerceIn(least, pair - least)
        layout.change(first) { it.copy(weight = weight) }.change(second) { it.copy(weight = pair - weight) }
    }

    fun close(id: Long) = _layout.update { layout -> layout.retain { it.id != id } }

    fun closeSession(sessionId: Long) =
        _layout.update { layout -> layout.retain { it.content.sessionId != sessionId } }

    private fun TilingLayout.withFocus(id: Long) =
        if (windows.none { it.id == id }) this else change(id) { it.copy(minimized = false) }.copy(focusedId = id)

    private fun TilingLayout.change(id: Long, transform: (WindowState) -> WindowState) =
        copy(windows = windows.map { if (it.id == id) transform(it) else it })

    private companion object {
        /** Lo mínimo que puede ocupar una ventana al arrastrar una separación. */
        const val MIN_SHARE = 0.15f
    }
}
