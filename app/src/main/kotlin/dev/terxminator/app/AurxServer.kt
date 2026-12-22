package dev.terxminator.app

import android.net.LocalServerSocket
import android.net.LocalSocket
import android.net.LocalSocketAddress
import android.os.Process
import android.system.ErrnoException
import android.system.Os
import dev.terxminator.aurx.AurxIo
import dev.terxminator.aurx.Request
import dev.terxminator.aurx.serveAurx
import java.io.File
import java.io.IOException
import java.util.concurrent.Semaphore
import kotlin.concurrent.thread

/**
 * Atiende al comando `aurx` de la shell local por un socket en [directory], que es solo de la app. Lo que
 * cada petición hace lo decide [handler].
 */
class AurxServer(private val directory: File, private val handler: (Request, AurxIo) -> Int) {
    private var bound: LocalSocket? = null // hay que conservarlo: si se recoge, se cierra el socket
    private val slots = Semaphore(MAX_CLIENTS)

    /** Empieza a escuchar, si no lo hace ya. */
    @Synchronized
    @Throws(IOException::class, ErrnoException::class)
    fun start() {
        if (bound != null) return
        directory.mkdirs()
        Os.chmod(directory.path, "700".toInt(8))
        val path = File(directory, SOCKET)
        path.delete() // el de un proceso anterior
        val socket = LocalSocket()
        socket.bind(LocalSocketAddress(path.path, LocalSocketAddress.Namespace.FILESYSTEM))
        Os.chmod(path.path, "600".toInt(8))
        val server = LocalServerSocket(socket.fileDescriptor)
        bound = socket
        thread(name = "aurx", isDaemon = true) { accept(server) }
    }

    private fun accept(server: LocalServerSocket) {
        while (true) {
            slots.acquireUninterruptibly() // las que sobran esperan su turno
            val client = try {
                server.accept()
            } catch (e: IOException) {
                Diagnostics.log("aurx dejó de escuchar: ${e.message}")
                synchronized(this) { bound = null } // la siguiente shell lo vuelve a intentar
                slots.release()
                return
            }
            thread(name = "aurx-cliente", isDaemon = true) {
                try {
                    serve(client)
                } catch (e: Throwable) { // un cliente roto nunca tumba la app
                    Diagnostics.log("aurx: $e")
                } finally {
                    slots.release()
                }
            }
        }
    }

    private fun serve(client: LocalSocket) = client.use {
        if (client.peerCredentials.uid != Process.myUid()) return@use
        client.soTimeout = REQUEST_TIMEOUT // quien no termina de pedir no ocupa el sitio
        serveAurx(
            client.inputStream,
            client.outputStream,
            closeInput = { client.shutdownInput() },
            started = { client.soTimeout = 0 },
            report = { Diagnostics.log("aurx: $it") },
            handler = handler,
        )
    }

    private companion object {
        const val SOCKET = "aurx.sock"
        const val MAX_CLIENTS = 4
        const val REQUEST_TIMEOUT = 10_000
    }
}
