package dev.terxminator.ssh

import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.net.InetAddress
import java.net.Socket
import java.net.SocketTimeoutException
import javax.net.SocketFactory

/**
 * Da por perdida la conexión si no llega nada en [limitMs]. El keep-alive de sshj provoca respuestas,
 * pero no basta para detectar el corte: con un envío atascado también se queda esperando su turno.
 * Requiere un SO_TIMEOUT menor que [limitMs]; sshj ignora esos timeouts y vuelve a leer.
 */
private class SilenceDetectingSocket(private val limitMs: Long) : Socket() {
    private val input by lazy { Input(super.getInputStream()) }

    override fun getInputStream(): InputStream = input

    private inner class Input(source: InputStream) : FilterInputStream(source) {
        private var lastReceived = System.nanoTime()

        override fun read(): Int = watching { super.read() }
        override fun read(b: ByteArray, off: Int, len: Int): Int = watching { super.read(b, off, len) }

        private inline fun watching(read: () -> Int): Int = try {
            read().also { lastReceived = System.nanoTime() }
        } catch (e: SocketTimeoutException) {
            if ((System.nanoTime() - lastReceived) / 1_000_000 < limitMs) throw e
            throw IOException("El servidor dejó de responder", e)
        }
    }
}

/** sshj solo usa la variante sin argumentos. */
internal class SilenceDetectingSocketFactory(private val limitMs: Long) : SocketFactory() {
    override fun createSocket(): Socket = SilenceDetectingSocket(limitMs)
    override fun createSocket(host: String?, port: Int) = unsupported()
    override fun createSocket(host: String?, port: Int, localHost: InetAddress?, localPort: Int) = unsupported()
    override fun createSocket(host: InetAddress?, port: Int) = unsupported()
    override fun createSocket(host: InetAddress?, port: Int, localHost: InetAddress?, localPort: Int) = unsupported()

    private fun unsupported(): Socket = throw UnsupportedOperationException()
}
