package dev.terxminator.app

import android.os.SystemClock
import android.view.KeyEvent

/**
 * Diagnóstico de las letras dobles, hasta confirmar [ImeEchoFilter]: por dónde entra cada pulsación y qué sale al servidor.
 * Nunca anota el texto, solo si es igual al anterior, así que puede estar siempre activo.
 */
object InputTrace {
    private var lastAt = 0L
    private var lastKey = 0
    private var lastOutput: ByteArray? = null

    /** Tecla de un teclado físico, antes de que la vea el teclado en pantalla. */
    fun physical(event: KeyEvent) = key("1 física ", event)

    /** Tecla que procesa termlib, sea física o enviada por el teclado en pantalla. */
    fun terminal(event: KeyEvent) = key("2 termlib", event)

    /** La última tecla repetía lo que ya escribió el teclado en pantalla. */
    fun discarded() = synchronized(this) { log("2 termlib DESCARTADA por repetida") }

    private fun key(stage: String, event: KeyEvent) {
        if (event.action == KeyEvent.ACTION_UP) return
        synchronized(this) {
            val same = if (event.keyCode == lastKey) " =tecla" else ""
            lastKey = event.keyCode
            // Solo el nombre de Esc y Atrás: el de una letra sería el texto.
            val name = if (event.keyCode == KeyEvent.KEYCODE_ESCAPE || event.keyCode == KeyEvent.KEYCODE_BACK) " ${KeyEvent.keyCodeToString(event.keyCode)}" else ""
            log("$stage$name acción=${event.action} disp=${event.deviceId} scan=${event.scanCode != 0} flags=0x${event.flags.toString(16)} rep=${event.repeatCount}$same")
        }
    }

    fun output(sessionId: String, data: ByteArray) = synchronized(this) {
        val same = if (lastOutput?.contentEquals(data) == true) " =IGUAL" else ""
        lastOutput = data.copyOf()
        val kind = if (data.firstOrNull() == 0x1b.toByte()) " (secuencia)" else ""
        log("3 salida  $sessionId bytes=${data.size}$kind$same")
    }

    private fun log(text: String) {
        val now = SystemClock.uptimeMillis()
        Diagnostics.log("[+${(now - lastAt).coerceAtMost(99_999)} ms] $text")
        lastAt = now
    }
}
