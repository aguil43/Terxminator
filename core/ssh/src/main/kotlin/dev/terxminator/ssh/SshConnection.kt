package dev.terxminator.ssh

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import net.schmizz.sshj.SSHClient
import net.schmizz.sshj.connection.channel.direct.Session
import net.schmizz.sshj.transport.DisconnectListener
import java.io.IOException
import java.util.concurrent.TimeUnit

/** Una conexión TCP autenticada; la shell y el SFTP son canales multiplexados sobre ella. */
class SshConnection internal constructor(
    private val client: SSHClient,
    private val io: CoroutineDispatcher,
) {
    private val disconnected = CompletableDeferred<Unit>()
    private val sftpLock = Mutex()
    private var sftp: SftpSession? = null

    init {
        client.transport.disconnectListener = DisconnectListener { _, _ -> disconnected.complete(Unit) }
    }

    val isConnected: Boolean get() = client.isConnected && !disconnected.isCompleted

    suspend fun awaitDisconnect() = disconnected.await()

    suspend fun openShell(size: TermSize, term: String = "xterm-256color"): ShellChannel = sshCall(io) {
        val session = client.startSession()
        try {
            session.allocatePTY(term, size.cols, size.rows, 0, 0, emptyMap())
            ShellChannel(session, session.startShell(), io)
        } catch (t: Throwable) {
            runCatching { session.close() }
            throw t
        }
    }

    /** Canal SFTP de esta conexión, abierto la primera vez que se pide. */
    suspend fun sftp(): SftpSession = sftpLock.withLock {
        sftp ?: SftpSession(sshCall(io) { client.newSFTPClient() }, io).also { sftp = it }
    }

    suspend fun close() {
        withContext(NonCancellable + io) { runCatching { client.disconnect() } }
        disconnected.complete(Unit)
    }
}

class ShellChannel internal constructor(
    private val session: Session,
    private val shell: Session.Shell,
    private val io: CoroutineDispatcher,
) {
    /**
     * Entrega la salida hasta que la shell termina y devuelve su código de salida (null si no lo
     * envió). Lanza IOException si se pierde la conexión. [onOutput] frena la lectura si va lento.
     */
    suspend fun pump(onOutput: (ByteArray) -> Unit): Int? {
        val buffer = ByteArray(BUFFER_SIZE)
        while (true) {
            val read = runInterruptible(io) { shell.inputStream.read(buffer) }
            if (read < 0) break
            if (read > 0) onOutput(buffer.copyOf(read))
        }
        // El servidor envía el código de salida después del EOF, justo antes de cerrar el canal.
        return runInterruptible(io) {
            try { shell.join(2, TimeUnit.SECONDS) } catch (_: IOException) { }
            (shell as? Session.Command)?.exitStatus
        }
    }

    suspend fun write(data: ByteArray) = sshCall(io) {
        shell.outputStream.write(data)
        shell.outputStream.flush()
    }

    suspend fun resize(size: TermSize) =
        sshCall(io) { shell.changeWindowDimensions(size.cols, size.rows, 0, 0) }

    suspend fun close() {
        withContext(NonCancellable + io) { runCatching { session.close() } }
    }

    private companion object { const val BUFFER_SIZE = 32 * 1024 }
}
