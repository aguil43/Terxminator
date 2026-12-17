package dev.terxminator.ssh

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import net.schmizz.sshj.SSHClient
import net.schmizz.sshj.connection.channel.direct.Session
import net.schmizz.sshj.transport.DisconnectListener
import java.io.IOException
import java.net.Socket
import java.util.concurrent.TimeUnit

/** Una conexión TCP autenticada; la shell y el SFTP son canales multiplexados sobre ella. */
class SshConnection internal constructor(
    private val client: SSHClient,
    private val io: CoroutineDispatcher,
) {
    private val disconnected = CompletableDeferred<String>()
    private val sftpLock = Mutex()
    private var sftp: SftpSession? = null

    init {
        client.transport.disconnectListener = DisconnectListener { reason, message ->
            disconnected.complete(message?.takeIf { it.isNotBlank() } ?: reason.toString())
        }
    }

    val isConnected: Boolean get() = client.isConnected && !disconnected.isCompleted

    /** Espera a que se pierda la conexión y devuelve el motivo. */
    suspend fun awaitDisconnect(): String = disconnected.await()

    suspend fun openShell(size: TermSize, term: String = "xterm-256color"): ShellChannel = sshCall(io) {
        val session = client.startSession()
        try {
            session.allocatePTY(term, size.cols, size.rows, 0, 0, emptyMap())
            ShellChannel(session, session.startShell(), disconnected, io)
        } catch (t: Throwable) {
            runCatching { session.close() }
            throw t
        }
    }

    /** Canal SFTP de esta conexión, abierto la primera vez que se pide. */
    suspend fun sftp(): SftpSession = sftpLock.withLock {
        sftp ?: SftpSession(sshCall(io) { client.newSFTPClient() }, io).also { sftp = it }
    }

    /**
     * Si la red ha caído, la despedida de SSH puede quedarse esperando a un envío atascado: solo se
     * intenta con la conexión viva y con un límite. Cerrar el socket desbloquea cualquier envío.
     */
    suspend fun close() {
        withContext(NonCancellable + io) {
            val socket: Socket? = client.socket
            if (disconnected.isCompleted) runCatching { socket?.close() }
            val limit = launch {
                delay(GOODBYE_TIMEOUT_MS)
                runCatching { socket?.close() }
            }
            runCatching { client.disconnect() }
            limit.cancel()
        }
        disconnected.complete("Cerrada por la app")
    }

    private companion object { const val GOODBYE_TIMEOUT_MS = 2_000L }
}

class ShellChannel internal constructor(
    private val session: Session,
    private val shell: Session.Shell,
    private val disconnected: Deferred<String>,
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

    /**
     * Se abandona si cae la conexión: un envío a la espera de espacio retiene un cerrojo que sshj
     * necesita para dar la conexión por perdida, y ambos se quedarían bloqueados.
     */
    suspend fun write(data: ByteArray): Unit = coroutineScope {
        val pending = async {
            try {
                runInterruptible(io) {
                    shell.outputStream.write(data)
                    shell.outputStream.flush()
                }
            } catch (e: IOException) {
                ensureActive() // si se canceló, el error es consecuencia de la interrupción
                throw SshFailure.Network(e)
            }
        }
        select {
            pending.onAwait { }
            disconnected.onAwait {
                pending.cancel()
                throw SshFailure.Network(IOException("Conexión perdida"))
            }
        }
    }

    suspend fun resize(size: TermSize) =
        sshCall(io) { shell.changeWindowDimensions(size.cols, size.rows, 0, 0) }

    suspend fun close() {
        withContext(NonCancellable + io) { runCatching { session.close() } }
    }

    private companion object { const val BUFFER_SIZE = 32 * 1024 }
}
