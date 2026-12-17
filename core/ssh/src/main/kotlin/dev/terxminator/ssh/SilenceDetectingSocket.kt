package dev.terxminator.ssh

import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.net.InetAddress
import java.net.Socket
import java.net.SocketTimeoutException
import javax.net.SocketFactory

/**
 * Da por perdida la conexión tras [maxTimeouts] esperas seguidas sin recibir nada. El keep-alive de sshj
 * provoca respuestas, pero no basta para detectar el corte: con un envío atascado también se queda
 * esperando su turno. Cuenta esperas y no tiempo transcurrido: si el sistema congela la app, al volver
 * la conexión puede seguir viva. Requiere un SO_TIMEOUT; sshj ignora esos timeouts y vuelve a leer.
 */
private class SilenceDetectingSocket(private val maxTimeouts: Int) : Socket() {
    private val input by lazy { Input(super.getInputStream()) }

    override fun getInputStream(): InputStream = input

    private inner class Input(source: InputStream) : FilterInputStream(source) {
        private var timeouts = 0

        override fun read(): Int = watching { super.read() }
        override fun read(b: ByteArray, off: Int, len: Int): Int = watching { super.read(b, off, len) }

        private inline fun watching(read: () -> Int): Int = try {
            read().also { timeouts = 0 }
        } catch (e: SocketTimeoutException) {
            if (++timeouts < maxTimeouts) throw e
            throw IOException("El servidor dejó de responder", e)
        }
    }
}

/** sshj solo usa la variante sin argumentos. */
internal class SilenceDetectingSocketFactory(private val maxTimeouts: Int) : SocketFactory() {
    override fun createSocket(): Socket = SilenceDetectingSocket(maxTimeouts)
    override fun createSocket(host: String?, port: Int) = unsupported()
    override fun createSocket(host: String?, port: Int, localHost: InetAddress?, localPort: Int) = unsupported()
    override fun createSocket(host: InetAddress?, port: Int) = unsupported()
    override fun createSocket(host: InetAddress?, port: Int, localHost: InetAddress?, localPort: Int) = unsupported()

    private fun unsupported(): Socket = throw UnsupportedOperationException()
}
