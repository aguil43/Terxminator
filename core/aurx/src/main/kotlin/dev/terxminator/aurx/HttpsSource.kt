package dev.terxminator.aurx

import java.io.FileNotFoundException
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.net.ConnectException
import java.net.InetAddress
import java.net.NoRouteToHostException
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.URI
import java.net.URISyntaxException
import java.net.URL
import java.net.UnknownHostException
import java.util.concurrent.CancellationException
import java.util.concurrent.ExecutionException
import java.util.concurrent.FutureTask
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLException
import javax.net.ssl.SSLSocketFactory
import kotlin.concurrent.thread

private const val MAX_REDIRECTS = 5
private val REDIRECTS = setOf(301, 302, 303, 307, 308)
private const val UNRESERVED = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-._~"

/** Cómo se abren las conexiones; los tests confían en su certificado y acortan las esperas. */
class Https(
    val connectTimeout: Int = 15_000,
    val readTimeout: Int = 20_000,
    val open: (URL) -> HttpsURLConnection = { it.openConnection() as HttpsURLConnection },
)

/** La URL de un index.json: HTTPS, sin usuario, consulta ni fragmento. Null si [text] no lo es. */
internal fun indexUrl(text: String): URI? = try {
    URI(text).takeIf {
        it.scheme.equals("https", ignoreCase = true) && it.host != null && it.port <= 65535 && it.rawUserInfo == null &&
            it.rawQuery == null && it.rawFragment == null && it.rawPath.endsWith("/index.json")
    }
} catch (_: URISyntaxException) {
    null
}

/**
 * Un repositorio en la red: las rutas son relativas a la carpeta de [index]. Solo HTTPS, también tras las
 * redirecciones, y con la verificación de certificado y nombre del sistema. Cancelar el comando de [io]
 * cierra la conexión.
 */
internal class HttpsSource(private val index: URI, private val io: AurxIo, private val https: Https) : PackageSource {
    override fun open(path: String, max: Long): InputStream {
        val encoded = path.split('/').joinToString("/", transform = ::encode)
        var url = URI(index.toString().removeSuffix("index.json") + encoded)
        repeat(MAX_REDIRECTS + 1) {
            io.checkCancelled()
            val connection = https.open(url.toURL())
            val sockets = Sockets(connection.sslSocketFactory)
            connection.sslSocketFactory = sockets
            connection.instanceFollowRedirects = false
            connection.connectTimeout = https.connectTimeout
            connection.readTimeout = https.readTimeout
            connection.useCaches = false
            connection.setRequestProperty("Accept-Encoding", "identity")
            connection.setRequestProperty("User-Agent", "aurx")
            // Sin reutilizar conexiones: cada una pasa por [sockets].
            connection.setRequestProperty("Connection", "close")
            // Resolver el nombre y conectar no se pueden interrumpir: se espera en otro hilo.
            val response = FutureTask { connection.responseCode }
            val hook = io.onCancel {
                response.cancel(false)
                sockets.close()
                connection.disconnect()
            }
            var handedOver = false
            try {
                thread(name = "aurx-https", isDaemon = true) { response.run() }
                val status = await(path, response)
                if (status == 200) {
                    val encoding = connection.contentEncoding
                    if (encoding != null && !encoding.equals("identity", ignoreCase = true)) {
                        fail(path, "el servidor la envía comprimida")
                    }
                    val declared = connection.contentLengthLong
                    if (declared > max) throw TooLarge()
                    val body = try {
                        connection.inputStream
                    } catch (e: IOException) {
                        failed(path, e, "la descarga se cortó")
                    }
                    handedOver = true
                    return Body(body, path, declared) {
                        hook.close()
                        connection.disconnect()
                    }
                }
                if (status == 404) throw FileNotFoundException(path)
                if (status !in REDIRECTS) {
                    fail(path, if (status < 0) "el servidor no habla HTTP" else "el servidor respondió HTTP $status")
                }
                url = redirect(path, url, connection.getHeaderField("Location"))
            } finally {
                if (!handedOver) {
                    hook.close()
                    connection.disconnect()
                }
            }
        }
        fail(path, "demasiadas redirecciones")
    }

    private fun await(path: String, response: FutureTask<Int>): Int = try {
        response.get()
    } catch (_: CancellationException) {
        throw AurxCancelled()
    } catch (e: ExecutionException) {
        val cause = e.cause as? Exception ?: throw e
        failed(path, cause, "se cortó la conexión")
    }

    private fun redirect(path: String, from: URI, location: String?): URI {
        val to = try {
            from.resolve(URI(location ?: fail(path, "redirección sin destino")))
        } catch (_: URISyntaxException) {
            fail(path, "redirección no válida")
        }
        if (!to.scheme.equals("https", ignoreCase = true)) fail(path, "el servidor redirige fuera de HTTPS")
        if (to.host == null || to.port > 65535 || to.rawUserInfo != null) fail(path, "redirección no válida")
        return to
    }

    private fun encode(segment: String) = segment.toByteArray().joinToString("") {
        val char = (it.toInt() and 0xff).toChar()
        if (char in UNRESERVED) char.toString() else "%%%02X".format(it)
    }

    /** El mensaje es propio: nada de lo que diga el servidor llega al terminal. */
    private fun failed(path: String, error: Exception, otherwise: String): Nothing {
        io.checkCancelled() // cerrar la conexión también hace fallar la lectura
        fail(
            path,
            when (error) {
                is UnknownHostException -> "no se encuentra el servidor (¿hay conexión?)"
                is ConnectException, is NoRouteToHostException -> "no se pudo conectar con el servidor"
                is SocketTimeoutException -> "el servidor tarda demasiado en responder"
                is SSLException -> "no hay conexión segura (certificado no válido o fallo de TLS)"
                else -> otherwise
            },
        )
    }

    private fun fail(path: String, reason: String): Nothing =
        throw AurxException(Exit.ERROR, "No se pudo descargar $path: $reason")

    /** El cuerpo de la respuesta; acabarse antes de lo anunciado ([declared], -1 si no) es un error de red. */
    private inner class Body(
        input: InputStream,
        private val path: String,
        private val declared: Long,
        private val release: () -> Unit,
    ) : FilterInputStream(input) {
        private var received = 0L

        override fun read(): Int {
            val one = ByteArray(1)
            var count = 0
            while (count == 0) count = read(one, 0, 1)
            return if (count < 0) -1 else one[0].toInt() and 0xff
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            io.checkCancelled()
            val count = try {
                super.read(buffer, offset, length)
            } catch (e: SocketTimeoutException) {
                failed(path, e, "")
            } catch (e: IOException) {
                io.checkCancelled()
                fail(path, "la descarga se cortó")
            }
            if (count >= 0) {
                received += count
            } else {
                io.checkCancelled()
                if (received < declared) fail(path, "la descarga se cortó")
            }
            return count
        }

        override fun close() = release()
    }
}

/** Anota los sockets de una conexión para cerrarlos desde otro hilo: disconnect() no siempre corta una lectura. */
private class Sockets(private val delegate: SSLSocketFactory) : SSLSocketFactory() {
    private val open = mutableListOf<Socket>()
    private var closed = false

    /** También cierra los que se creen después. */
    fun close() {
        val all = synchronized(open) {
            closed = true
            open.toList()
        }
        all.forEach(::closeQuietly)
    }

    private fun <T : Socket> T.tracked(): T {
        val late = synchronized(open) { closed.also { if (!it) open += this } }
        if (late) closeQuietly(this)
        return this
    }

    private fun closeQuietly(socket: Socket) {
        try {
            socket.close()
        } catch (_: IOException) {
            // ya no sirve
        }
    }

    override fun getDefaultCipherSuites(): Array<String> = delegate.defaultCipherSuites
    override fun getSupportedCipherSuites(): Array<String> = delegate.supportedCipherSuites
    override fun createSocket(): Socket = delegate.createSocket().tracked()

    // Sobre un socket ya conectado (así lo hace Android) se anota el de debajo.
    override fun createSocket(socket: Socket, host: String?, port: Int, autoClose: Boolean): Socket =
        delegate.createSocket(socket.tracked(), host, port, autoClose)

    override fun createSocket(host: String?, port: Int): Socket = delegate.createSocket(host, port).tracked()
    override fun createSocket(host: InetAddress?, port: Int): Socket = delegate.createSocket(host, port).tracked()
    override fun createSocket(host: String?, port: Int, local: InetAddress?, localPort: Int): Socket =
        delegate.createSocket(host, port, local, localPort).tracked()
    override fun createSocket(host: InetAddress?, port: Int, local: InetAddress?, localPort: Int): Socket =
        delegate.createSocket(host, port, local, localPort).tracked()
}
