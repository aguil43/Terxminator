package dev.terxminator.app

import dev.terxminator.session.DeadAccentFilter
import dev.terxminator.session.TerminalBackend
import dev.terxminator.ssh.TermSize
import org.connectbot.terminal.TerminalEmulator
import org.connectbot.terminal.TerminalEmulatorFactory

/** Único punto de unión con termlib (libvterm). Cambiar de emulador solo afecta a esta clase y a la UI. */
class TermlibBackend(
    onInput: (ByteArray) -> Unit,
    onResize: (TermSize) -> Unit,
) : TerminalBackend {
    val emulator: TerminalEmulator = TerminalEmulatorFactory.create(
        onKeyboardInput = DeadAccentFilter(onInput)::accept,
        onResize = { onResize(TermSize(cols = it.columns, rows = it.rows)) },
    )

    override fun feed(data: ByteArray) = emulator.writeInput(data)

    override fun close() = emulator.close()
}
