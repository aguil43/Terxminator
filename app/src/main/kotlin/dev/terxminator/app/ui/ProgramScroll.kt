package dev.terxminator.app.ui

import androidx.compose.animation.core.AnimationState
import androidx.compose.animation.core.animateDecay
import androidx.compose.animation.splineBasedDecay
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.unit.IntSize
import dev.terxminator.session.TerminalModes
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.sign

/** Qué hace deslizar en vertical sobre un terminal. */
enum class ScrollTarget {
    /** El historial del propio terminal (termlib): la pantalla normal, p. ej. tras un `cat`. */
    HISTORY,

    /** Eventos de rueda: el programa pidió el ratón (Claude Code, Neovim con mouse=a, tmux). */
    WHEEL,

    /** Flechas: pantalla alterna sin ratón (less, man), como el modo «alternate scroll» de xterm. */
    ARROWS,
}

fun TerminalModes.scrollTarget(): ScrollTarget = when {
    mouseTracking -> ScrollTarget.WHEEL
    alternateScreen -> ScrollTarget.ARROWS
    else -> ScrollTarget.HISTORY
}

/**
 * Deslizar en vertical cuando el terminal no tiene historial propio que mostrar: reclama el gesto en el
 * pase Initial, antes que termlib, que entonces lo abandona sin tomarlo por un toque. Con [ScrollTarget.HISTORY]
 * no toca nada. El toque, la pulsación larga (selección) y el pellizco (zoom) siguen siendo de termlib.
 *
 * [grid]: columnas y filas del terminal. [onStep]: un paso hacia el contenido anterior ([up]) o el
 * siguiente, en la celda [col], [row] (desde 1) bajo el dedo. Al soltar sigue con la inercia del gesto.
 */
fun Modifier.programScroll(
    target: () -> ScrollTarget,
    grid: () -> IntSize,
    onStep: (target: ScrollTarget, up: Boolean, col: Int, row: Int) -> Unit,
): Modifier = pointerInput(Unit) {
    val decay = splineBasedDecay<Float>(this)
    coroutineScope {
        var fling: Job? = null
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            fling?.cancel() // tocar detiene la inercia, como en cualquier lista
            val kind = target()
            if (kind == ScrollTarget.HISTORY) return@awaitEachGesture

            val cells = grid()
            if (cells.width <= 0 || cells.height <= 0) return@awaitEachGesture
            val rowHeight = size.height.toFloat() / cells.height
            val step = rowHeight * if (kind == ScrollTarget.WHEEL) WHEEL_ROWS else 1
            fun cell(at: Offset) = Pair(
                (at.x / size.width * cells.width).toInt().coerceIn(0, cells.width - 1) + 1,
                (at.y / size.height * cells.height).toInt().coerceIn(0, cells.height - 1) + 1,
            )
            var pending = 0f
            fun emit(at: Offset) {
                // El programa salió (p. ej. durante la inercia): la shell recibiría la rueda como texto.
                if (target() != kind) {
                    pending = 0f
                    return
                }
                val (col, row) = cell(at)
                while (abs(pending) >= step) {
                    // Dedo hacia abajo: se ve lo anterior, como al desplazar el historial.
                    onStep(kind, pending > 0, col, row)
                    pending -= step * sign(pending)
                }
            }

            val tracker = VelocityTracker().apply { addPosition(down.uptimeMillis, down.position) }
            var total = Offset.Zero
            var position = down.position
            var claimed = false
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                if (!claimed && event.changes.count { it.pressed } > 1) return@awaitEachGesture // pellizco
                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                if (!change.pressed) {
                    if (claimed) change.consume()
                    break
                }
                val delta = change.positionChange()
                position = change.position
                tracker.addPosition(change.uptimeMillis, change.position)
                if (!claimed) {
                    // Quieto hasta la pulsación larga: es una selección de termlib.
                    if (change.uptimeMillis - down.uptimeMillis > viewConfiguration.longPressTimeoutMillis) {
                        return@awaitEachGesture
                    }
                    total += delta
                    if (total.getDistance() <= viewConfiguration.touchSlop) continue
                    if (abs(total.y) <= abs(total.x)) return@awaitEachGesture // horizontal: no es nuestro
                    claimed = true
                    pending = total.y
                } else {
                    pending += delta.y
                }
                event.changes.forEach { it.consume() }
                emit(position)
            }
            if (!claimed) return@awaitEachGesture

            val velocity = tracker.calculateVelocity().y
            if (abs(velocity) < MIN_FLING_VELOCITY) return@awaitEachGesture
            val at = position
            fling = launch {
                var last = 0f
                AnimationState(initialValue = 0f, initialVelocity = velocity).animateDecay(decay) {
                    pending += value - last
                    last = value
                    emit(at)
                }
            }
        }
    }
}

/** Filas que recorre el dedo por cada paso de rueda: los programas suelen moverse 3 líneas por paso. */
private const val WHEEL_ROWS = 3

/** px/s por debajo de los cuales soltar no deja inercia. */
private const val MIN_FLING_VELOCITY = 300f
