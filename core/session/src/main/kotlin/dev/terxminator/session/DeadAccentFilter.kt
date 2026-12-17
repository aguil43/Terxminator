package dev.terxminator.session

import java.text.Normalizer

/**
 * Algunos teclados (SwiftKey) confirman el acento suelto y después la letra ya acentuada: "´" y "á".
 * Retiene el acento hasta la siguiente entrada y lo descarta si esta ya lo incluye.
 *
 * Solo "´" y "¨": "`", "^" y "~" se usan en la shell y deben llegar al momento.
 * Espera un bloque por cada texto confirmado y llamadas desde un único hilo.
 */
class DeadAccentFilter(private val send: (ByteArray) -> Unit) {
    private var pending: String? = null

    fun accept(data: ByteArray) {
        val accent = pending
        pending = null
        // Dos bytes es lo que ocupan "´" y "¨" en UTF-8.
        val text = if (data.size == 2) data.toString(Charsets.UTF_8) else null
        if (accent != null) {
            if (data.size == 1 && data[0] == DELETE) return // borra el acento, que aún no se había enviado
            if (text == accent) return send(data) // repetirlo es la forma de escribirlo suelto
            if (!startsWithAccented(data, COMBINING.getValue(accent))) send(accent.toByteArray())
        }
        if (text in COMBINING) pending = text else send(data)
    }

    private fun startsWithAccented(data: ByteArray, combining: Char): Boolean {
        val first = data.toString(Charsets.UTF_8).take(1)
        val decomposed = Normalizer.normalize(first, Normalizer.Form.NFD)
        return decomposed.length > 1 && combining in decomposed
    }

    private companion object {
        const val DELETE: Byte = 0x7f
        val COMBINING = mapOf("´" to '\u0301', "¨" to '\u0308')
    }
}
