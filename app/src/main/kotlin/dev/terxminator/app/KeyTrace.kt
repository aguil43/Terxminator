package dev.terxminator.app

import android.view.KeyEvent

/**
 * Diagnóstico temporal para analizar termlib con Neovim y SwiftKey: registra en [Diagnostics] lo que
 * llega del teclado y los modos de terminal que pide el servidor. Desactivado por defecto, porque
 * registraría también las contraseñas que se escriban.
 */
object KeyTrace {
    @Volatile var enabled = false

    /** Eventos de tecla que ve termlib antes de traducirlos (teclas especiales, físicas o de SwiftKey). */
    fun key(event: KeyEvent) {
        if (!enabled) return
        val action = when (event.action) {
            KeyEvent.ACTION_DOWN -> "pulsa"
            KeyEvent.ACTION_UP -> "suelta"
            else -> "acción ${event.action}"
        }
        val char = event.unicodeChar.takeIf { it > 0 }?.let { " carácter=${printable(String(Character.toChars(it)))}" } ?: ""
        Diagnostics.log(
            "tecla $action ${KeyEvent.keyCodeToString(event.keyCode)} meta=0x${event.metaState.toString(16)}" +
                "$char repetición=${event.repeatCount} origen=0x${event.source.toString(16)}",
        )
    }

    /** [stage]: "termlib" es lo que genera termlib; "envío", lo que sale al servidor tras el filtro de acentos. */
    fun input(stage: String, data: ByteArray) {
        if (enabled) Diagnostics.log("$stage ${describe(data)}")
    }

    fun describe(data: ByteArray): String = printable(data.toString(Charsets.UTF_8)) + " [" +
        data.joinToString(" ") { "%02x".format(it) } + "]"

    private fun printable(text: String) = buildString {
        for (c in text) when {
            c == '\u001b' -> append("ESC")
            c == '\u007f' -> append("DEL")
            c == ' ' -> append("␠")
            c.code < 0x20 -> append('^').append((c.code + 0x40).toChar())
            else -> append(c)
        }
    }
}

/**
 * Busca en la salida del servidor las secuencias que cambian cómo debe responder el teclado: teclas
 * de cursor en modo aplicación, pegado entre corchetes, pantalla alternativa, ratón, forma del cursor
 * y los protocolos de teclado extendido (kitty, modifyOtherKeys). Conserva el estado entre bloques.
 */
class TerminalModeWatcher(private val log: (String) -> Unit) {
    private val seq = StringBuilder()
    private var inSequence = false

    fun scan(data: ByteArray) {
        for (b in data) {
            val c = (b.toInt() and 0xff).toChar()
            if (c == '\u001b') {
                inSequence = true
                seq.setLength(0)
                continue
            }
            if (!inSequence) continue
            seq.append(c)
            when {
                seq.length == 1 && c != '[' -> { // ESC seguido de un solo carácter
                    inSequence = false
                    describeEscape(c)?.let(log)
                }
                seq.length > 1 && c in '\u0040'..'\u007e' -> {
                    inSequence = false
                    describeCsi(seq.substring(1))?.let(log)
                }
                seq.length > 40 -> inSequence = false
            }
        }
    }

    private fun describeEscape(c: Char) = when (c) {
        '=' -> "modo: teclado numérico en modo aplicación (ESC =)"
        '>' -> "modo: teclado numérico normal (ESC >)"
        else -> null
    }

    private fun describeCsi(body: String): String? {
        val final = body.last()
        val params = body.dropLast(1)
        if (params.startsWith("?") && (final == 'h' || final == 'l')) {
            val on = if (final == 'h') "activa" else "desactiva"
            val names = params.drop(1).split(';').mapNotNull { DEC_MODES[it]?.let { name -> "$name (?$it)" } }
            return if (names.isEmpty()) null else "modo: $on ${names.joinToString(", ")}"
        }
        return when {
            final == 'q' && params.endsWith(" ") -> "modo: forma del cursor ${params.trim()} (DECSCUSR)"
            final == 'u' && params.startsWith(">") -> "modo: el servidor activa el protocolo de teclado kitty (CSI $body)"
            final == 'u' && params.startsWith("<") -> "modo: el servidor desactiva el protocolo de teclado kitty (CSI $body)"
            final == 'u' && params.startsWith("?") -> "modo: el servidor pregunta por el protocolo de teclado kitty (CSI $body)"
            final == 'm' && params.startsWith(">4") -> "modo: modifyOtherKeys (CSI $body)"
            final == 'c' && (params.isEmpty() || params == "0" || params == ">" || params == ">0") ->
                "modo: el servidor pide los atributos del terminal (CSI $body)"
            else -> null
        }
    }

    private companion object {
        val DEC_MODES = mapOf(
            "1" to "teclas de cursor en modo aplicación",
            "12" to "cursor parpadeante",
            "25" to "cursor visible",
            "1000" to "ratón: clics",
            "1002" to "ratón: arrastre",
            "1003" to "ratón: todo movimiento",
            "1004" to "avisos de foco",
            "1006" to "ratón: formato SGR",
            "1049" to "pantalla alternativa",
            "2004" to "pegado entre corchetes",
            "2026" to "actualización sincronizada",
        )
    }
}
