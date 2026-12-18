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
    private val modes = TerminalModeWatcher(Diagnostics::log)

    private val accents = DeadAccentFilter { data ->
        KeyTrace.input("envío", data)
        onInput(data)
    }

    val emulator: TerminalEmulator = TerminalEmulatorFactory.create(
        onKeyboardInput = { data ->
            KeyTrace.input("termlib", data)
            accents.accept(data)
        },
        onResize = { onResize(TermSize(cols = it.columns, rows = it.rows)) },
    )

    override fun feed(data: ByteArray) {
        if (KeyTrace.enabled) modes.scan(data)
        emulator.writeInput(data)
    }

    override fun close() = emulator.close()
}
