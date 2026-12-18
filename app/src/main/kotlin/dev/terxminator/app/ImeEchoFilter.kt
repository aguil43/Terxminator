package dev.terxminator.app

import android.view.KeyCharacterMap
import android.view.KeyEvent

/**
 * Evita letras dobles con teclado físico. SwiftKey recibe cada tecla antes que el terminal y escribe él el
 * texto, pero a veces empieza a devolver además la tecla como si no la hubiera usado, y entraría dos veces.
 *
 * Descarta la tecla devuelta solo si SwiftKey ya escribió por esa misma pulsación. Si no escribió nada
 * (Enter, flechas, Ctrl+letra u otro teclado en pantalla), la tecla sigue su camino.
 *
 * Usar solo desde el hilo principal.
 */
class ImeEchoFilter {
    private class Press(val keyCode: Int, val time: Long, val isText: Boolean) {
        var written = false
    }

    /** Pulsaciones recientes, en orden: al escribir rápido llega la siguiente antes de resolver la anterior. */
    private val presses = ArrayDeque<Press>()
    private var processingKey = false

    /** Tecla física, antes de que la vea el teclado en pantalla. */
    fun onPhysicalKey(event: KeyEvent) {
        if (event.action != KeyEvent.ACTION_DOWN || event.deviceId == KeyCharacterMap.VIRTUAL_KEYBOARD) return
        val char = event.unicodeChar
        press(event.keyCode, event.eventTime, char and KeyCharacterMap.COMBINING_ACCENT != 0 || char >= ' '.code)
    }

    /** Tecla que llega al terminal. true si repite lo que ya escribió el teclado en pantalla. */
    fun isEcho(event: KeyEvent): Boolean {
        if (event.action != KeyEvent.ACTION_DOWN || KeyEvent.isModifierKey(event.keyCode)) return false
        return key(event.keyCode, event.eventTime, fromIme = event.deviceId == KeyCharacterMap.VIRTUAL_KEYBOARD)
    }

    internal fun press(keyCode: Int, time: Long, isText: Boolean) {
        while (presses.isNotEmpty() && time - presses.first().time > MAX_AGE_MS) presses.removeFirst()
        presses += Press(keyCode, time, isText)
        processingKey = false
    }

    internal fun key(keyCode: Int, time: Long, fromIme: Boolean): Boolean {
        if (fromIme) {
            presses.firstOrNull { it.keyCode == keyCode && !it.written }?.written = true
        } else {
            val index = presses.indexOfFirst { it.keyCode == keyCode && it.time == time }
            if (index >= 0) {
                val echo = presses[index].written
                repeat(index + 1) { presses.removeFirst() }
                if (echo) return true
            }
        }
        processingKey = true
        return false
    }

    /** termlib acaba de procesar una entrada: si no venía de una tecla, es texto del teclado en pantalla. */
    fun onInputProcessed() {
        if (!processingKey) presses.firstOrNull { it.isText && !it.written }?.written = true
        processingKey = false
    }

    private companion object {
        const val MAX_AGE_MS = 1000L
    }
}

/** Compartido por todas las ventanas: el teclado es uno solo. */
val imeEchoes = ImeEchoFilter()
