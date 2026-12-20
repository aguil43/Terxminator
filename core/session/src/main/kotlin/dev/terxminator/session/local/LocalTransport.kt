package dev.terxminator.session.local

import dev.terxminator.session.SessionFiles
import dev.terxminator.session.TerminalChannel
import dev.terxminator.session.TerminalEndpoint
import dev.terxminator.session.TerminalTransport
import dev.terxminator.session.TransportFactory
import dev.terxminator.session.TransportState
import dev.terxminator.ssh.FileAccess
import dev.terxminator.ssh.TermSize
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Shells de este mismo equipo. No hay conexión que perder: está listo en cuanto arranca. */
class LocalTransport(
    private val launcher: PtyLauncher,
    private val command: PtyCommand,
    private val files: FileAccess,
) : TerminalTransport, SessionFiles {
    override val title = "Terminal local"
    override val subtitle = "Este dispositivo"
    override val startupCommand: String? = null

    private val _state = MutableStateFlow<TransportState>(TransportState.Idle)
    override val state: Flow<TransportState> = _state.asStateFlow()

    override fun start() {
        _state.compareAndSet(TransportState.Idle, TransportState.Ready(LocalEndpoint(launcher, command)))
    }

    override fun retryNow() = Unit

    override suspend fun openFiles() = files

    /** Al dejar de estar listo, la sesión cancela su shell, y eso termina el proceso. */
    override suspend fun close() {
        _state.value = TransportState.Idle
    }

    companion object {
        fun factory(launcher: PtyLauncher, command: PtyCommand, files: FileAccess) =
            TransportFactory { LocalTransport(launcher, command, files) }
    }
}

private class LocalEndpoint(private val launcher: PtyLauncher, private val command: PtyCommand) : TerminalEndpoint {
    override val isAlive get() = true

    override suspend fun openChannel(size: TermSize): TerminalChannel {
        var process: PtyProcess? = null
        try {
            withContext(Dispatchers.IO) { process = launcher.start(command, size) }
            return LocalChannel(checkNotNull(process))
        } catch (e: Throwable) {
            process?.close() // cancelado cuando ya había arrancado
            throw e
        }
    }
}

private class LocalChannel(private val process: PtyProcess) : TerminalChannel {
    override suspend fun pump(onOutput: (ByteArray) -> Unit): Int? = coroutineScope {
        // Cancelar la corrutina no interrumpe una lectura bloqueada: hay que cerrar el proceso.
        val closer = launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                awaitCancellation()
            } finally {
                process.close()
            }
        }
        val status = withContext(Dispatchers.IO) {
            val buffer = ByteArray(BUFFER_BYTES)
            while (true) {
                val count = process.read(buffer)
                if (count < 0) break
                onOutput(buffer.copyOf(count))
            }
            process.waitFor()
        }
        closer.cancel()
        status
    }

    override suspend fun write(data: ByteArray) = withContext(Dispatchers.IO) { process.write(data) }
    override suspend fun resize(size: TermSize) = process.resize(size)
    override suspend fun close() = withContext(NonCancellable + Dispatchers.IO) { process.close() }

    private companion object { const val BUFFER_BYTES = 16 * 1024 }
}
