package dev.terxminator.session

/**
 * Modos que el programa pide al terminal y que el emulador (termlib) no atiende: el ratón. Lee la misma
 * salida que el emulador, sin modificarla, y sigue la pantalla alterna para saber si hay historial.
 *
 * Claude Code, Neovim o tmux activan la pantalla alterna (sin historial) y piden eventos de ratón para
 * desplazarse; sin ellos, deslizar en el terminal no haría nada.
 *
 * [accept] se llama desde un único hilo (el que lee la salida); los modos se leen desde cualquiera.
 */
class TerminalModes {
    /** Pantalla alterna (modos 47, 1047, 1049): no tiene historial que desplazar. */
    @Volatile var alternateScreen = false
        private set

    /** El programa quiere eventos del ratón, rueda incluida (modos 1000, 1002, 1003). */
    @Volatile var mouseTracking = false
        private set

    @Volatile var mouseEncoding = MouseEncoding.X10
        private set

    /**
     * El programa protege el pegado (modo 2004): recibe el texto marcado y no ejecuta cada línea al
     * llegar. Lo activan bash, zsh, Neovim o Claude Code; no la shell local (mksh).
     */
    @Volatile var bracketedPaste = false
        private set

    private val tracking = BooleanArray(3) // 1000, 1002, 1003: cada uno se activa y desactiva por separado
    private var sgr = false
    private var urxvt = false

    private var state = State.GROUND
    private val params = StringBuilder()

    fun accept(data: ByteArray) {
        for (byte in data) step(byte.toInt() and 0xFF)
    }

    private fun step(b: Int) {
        when (state) {
            State.GROUND -> if (b == ESC) state = State.ESCAPE
            State.ESCAPE -> state = when (b) {
                '['.code -> State.CSI.also { params.setLength(0) }
                'c'.code -> State.GROUND.also { reset() } // RIS: reinicio completo
                ESC -> State.ESCAPE
                else -> State.GROUND
            }
            State.CSI -> when (b) {
                in 0x40..0x7E -> {
                    state = State.GROUND
                    if (params.startsWith('?') && (b == 'h'.code || b == 'l'.code)) setModes(b == 'h'.code)
                }
                in 0x20..0x3F -> if (params.length < MAX_PARAMS) params.append(b.toChar()) else state = State.GROUND
                ESC -> state = State.ESCAPE // secuencia cortada: empieza otra
                else -> Unit // los controles C0 se ejecutan dentro de una CSI sin interrumpirla
            }
        }
    }

    private fun setModes(on: Boolean) {
        params.substring(1).split(';').forEach { mode ->
            when (mode) {
                "47", "1047", "1049" -> alternateScreen = on
                "1000" -> tracking[0] = on
                "1002" -> tracking[1] = on
                "1003" -> tracking[2] = on
                "1006" -> sgr = on
                "1015" -> urxvt = on
                "2004" -> bracketedPaste = on
            }
        }
        publish()
    }

    private fun reset() {
        alternateScreen = false
        tracking.fill(false)
        sgr = false
        urxvt = false
        bracketedPaste = false
        publish()
    }

    private fun publish() {
        mouseTracking = tracking.any { it }
        mouseEncoding = when {
            sgr -> MouseEncoding.SGR
            urxvt -> MouseEncoding.URXVT
            else -> MouseEncoding.X10
        }
    }

    private enum class State { GROUND, ESCAPE, CSI }

    private companion object {
        const val ESC = 0x1B
        const val MAX_PARAMS = 64
    }
}

enum class MouseEncoding { X10, URXVT, SGR }

/**
 * Un paso de la rueda del ratón en la celda [col], [row] (desde 1), como lo espera el programa.
 * [up]: hacia el contenido anterior.
 */
fun mouseWheel(up: Boolean, col: Int, row: Int, encoding: MouseEncoding): ByteArray {
    val button = if (up) WHEEL_UP else WHEEL_DOWN
    return when (encoding) {
        MouseEncoding.SGR -> "\u001b[<$button;$col;${row}M".toByteArray()
        MouseEncoding.URXVT -> "\u001b[${button + 32};$col;${row}M".toByteArray()
        // Un byte por coordenada: no llega más allá de la columna 223.
        MouseEncoding.X10 -> byteArrayOf(
            0x1B, '['.code.toByte(), 'M'.code.toByte(),
            (button + 32).toByte(), (col.coerceIn(1, 223) + 32).toByte(), (row.coerceIn(1, 223) + 32).toByte(),
        )
    }
}

private const val WHEEL_UP = 64
private const val WHEEL_DOWN = 65

/**
 * Texto del portapapeles listo para el terminal: los saltos de línea como Intro (CR), igual que xterm,
 * y sin caracteres de control. Un Esc pegado podría cerrar antes de tiempo el pegado protegido
 * (`ESC[201~`) y hacer que el resto se ejecutara como órdenes.
 */
fun cleanPaste(text: String): String = buildString(text.length) {
    var i = 0
    while (i < text.length) {
        val c = text[i]
        when {
            c == '\r' -> {
                append('\r')
                if (i + 1 < text.length && text[i + 1] == '\n') i++
            }
            c == '\n' -> append('\r')
            c == '\t' -> append(c)
            c < ' ' || c == '\u007f' || c in '\u0080'..'\u009f' -> Unit
            else -> append(c)
        }
        i++
    }
}

/** Líneas que se ejecutarían una a una al pegar sin protección; un Intro solo al final no cuenta. */
fun pastedLines(cleaned: String): Int = cleaned.trimEnd('\r').count { it == '\r' } + 1

/** Qué hacer con un texto pegado. */
sealed interface PastePlan {
    val text: String

    data class Send(override val text: String) : PastePlan

    /** Varias líneas sin protección: se ejecutarían una a una, así que se pregunta antes. */
    data class Confirm(override val text: String, val lines: Int) : PastePlan
}

/** null si no queda nada que pegar tras limpiarlo. */
fun planPaste(text: String, bracketedPaste: Boolean): PastePlan? {
    val clean = cleanPaste(text)
    if (clean.isEmpty()) return null
    val lines = pastedLines(clean)
    return if (lines > 1 && !bracketedPaste) PastePlan.Confirm(clean, lines) else PastePlan.Send(clean)
}
