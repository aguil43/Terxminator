package dev.terxminator.app

import dev.terxminator.session.DeadAccentFilter
import dev.terxminator.session.TerminalBackend
import dev.terxminator.session.TerminalModes
import dev.terxminator.session.TerminalRequest
import dev.terxminator.session.mouseWheel
import dev.terxminator.app.ui.ScrollTarget
import dev.terxminator.ssh.TermSize
import org.connectbot.terminal.TerminalEmulator
import org.connectbot.terminal.TerminalEmulatorFactory
import org.connectbot.terminal.VTermKey

/** Único punto de unión con termlib (libvterm). Cambiar de emulador solo afecta a esta clase y a la UI. */
class TermlibBackend(
    private val onInput: (ByteArray) -> Unit,
    onResize: (TermSize) -> Unit,
    onRequest: (TermlibBackend, TerminalRequest) -> Unit = { _, _ -> },
) : TerminalBackend {
    private val accents = DeadAccentFilter(onInput)

    val emulator: TerminalEmulator = TerminalEmulatorFactory.create(
        onKeyboardInput = {
            InputTrace.output(hashCode().toString(16), it)
            accents.accept(it)
        },
        onResize = { onResize(TermSize(cols = it.columns, rows = it.rows)) },
    )

    /** Lo que termlib no atiende: pantalla alterna y ratón, para desplazarse en Claude Code o Neovim. */
    val modes = TerminalModes { onRequest(this, it) }

    /** Respuesta a una petición del programa (ver [TerminalRequest]): directa, no es texto del teclado. */
    fun respond(data: ByteArray) = onInput(data)

    override fun feed(data: ByteArray) {
        modes.accept(data)
        emulator.writeInput(data)
    }

    /** Texto ya limpio (cleanPaste). libvterm lo marca como pegado si el programa lo pidió (modo 2004). */
    fun paste(text: String) = emulator.pasteText(text)

    /** Como pulsar Esc en el terminal; pasa por el filtro de acentos, que descarta uno pendiente. */
    fun escape(modifiers: Int) = emulator.dispatchKey(modifiers, VTermKey.ESCAPE)

    /** Un paso al deslizar sobre un programa que no deja historial (ver programScroll). */
    fun scrollStep(target: ScrollTarget, up: Boolean, col: Int, row: Int) {
        when (target) {
            // Directo al transporte: no es texto del teclado y no debe pasar por el filtro de acentos.
            ScrollTarget.WHEEL -> onInput(mouseWheel(up, col, row, modes.mouseEncoding))
            // libvterm elige la secuencia según el modo de cursor que pidió el programa.
            ScrollTarget.ARROWS -> emulator.dispatchKey(0, if (up) VTermKey.UP else VTermKey.DOWN)
            ScrollTarget.HISTORY -> Unit
        }
    }

    override fun close() = emulator.close()
}
