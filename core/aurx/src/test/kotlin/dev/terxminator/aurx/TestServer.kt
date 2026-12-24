package dev.terxminator.aurx

import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.net.InetAddress
import java.net.Socket
import java.security.KeyStore
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.TrustManagerFactory
import kotlin.concurrent.thread

private val PASSWORD = "secreto".toCharArray()

/** Un certificado autofirmado para [names], hecho con el keytool del JDK. */
class TestCertificate(names: String) {
    private val store: KeyStore

    init {
        val folder = kotlin.io.path.createTempDirectory("aurx-tls").toFile()
        val file = File(folder, "llaves.p12")
        val keytool = File(System.getProperty("java.home"), "bin/keytool").path
        val process = ProcessBuilder(
            keytool, "-genkeypair", "-keyalg", "EC", "-alias", "aurx", "-dname", "CN=aurx", "-ext", "SAN=$names",
            "-storetype", "PKCS12", "-keystore", file.path, "-storepass", String(PASSWORD),
        ).redirectErrorStream(true).start()
        val output = process.inputStream.readBytes().decodeToString()
        check(process.waitFor() == 0) { output }
        store = KeyStore.getInstance("PKCS12").apply { file.inputStream().use { load(it, PASSWORD) } }
        folder.deleteRecursively()
    }

    fun server(): SSLContext = SSLContext.getInstance("TLS").apply {
        val keys = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm())
        keys.init(store, PASSWORD)
        init(keys.keyManagers, null, null)
    }

    /** Solo confía en este certificado. */
    fun client(): SSLSocketFactory = SSLContext.getInstance("TLS").run {
        val trusted = KeyStore.getInstance("PKCS12").apply { load(null, null) }
        trusted.setCertificateEntry("aurx", store.getCertificate("aurx"))
        val trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
        trust.init(trusted)
        init(null, trust.trustManagers, null)
        socketFactory
    }

    fun https(connectTimeout: Int = 5_000, readTimeout: Int = 5_000) = Https(connectTimeout, readTimeout) { url ->
        (url.openConnection() as HttpsURLConnection).also { it.sslSocketFactory = client() }
    }
}

/**
 * Un servidor HTTPS en este equipo que sirve [folder] bajo /repo/. [routes] cambia la respuesta de una ruta:
 * escribe lo que quiera, tal cual, y al volver se cierra la conexión.
 */
class TestServer(certificate: TestCertificate, private val folder: File) : Closeable {
    private val server = certificate.server().serverSocketFactory
        .createServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
    private val clients = CopyOnWriteArrayList<Socket>()
    private val closed = CountDownLatch(1)
    private val stalled = CountDownLatch(1)

    val routes = HashMap<String, (OutputStream) -> Unit>()

    /** Las cabeceras de cada petición recibida. */
    val requests = CopyOnWriteArrayList<String>()
    val base = "https://127.0.0.1:${server.localPort}"
    val index = "$base/repo/index.json"

    init {
        thread(isDaemon = true) {
            while (true) {
                val client = try {
                    server.accept()
                } catch (_: IOException) {
                    break
                }
                clients += client
                thread(isDaemon = true) { serve(client) }
            }
        }
    }

    private fun serve(client: Socket) {
        try {
            client.use {
                val head = ByteArrayOutputStream()
                val input = it.getInputStream()
                while (!head.toString().endsWith("\r\n\r\n")) {
                    val next = input.read()
                    if (next < 0) return
                    head.write(next)
                }
                requests += head.toString()
                val path = head.toString().substringAfter(' ').substringBefore(' ')
                val output = it.getOutputStream()
                (routes[path] ?: { out -> file(path, out) })(output)
                output.flush()
            }
        } catch (_: IOException) {
            // el cliente cortó
        }
    }

    private fun file(path: String, output: OutputStream) {
        val file = File(folder, path.substringBefore('?').removePrefix("/repo/").replace("%2B", "+"))
        if (path.startsWith("/repo/") && file.isFile) {
            output.reply(body = file.readBytes())
        } else {
            output.reply(404)
        }
    }

    /** Deja la respuesta a medias hasta que se cierre el servidor. */
    fun stall(output: OutputStream) {
        output.flush()
        stalled.countDown()
        closed.await()
    }

    fun awaitStall() = check(stalled.await(10, TimeUnit.SECONDS))

    override fun close() {
        closed.countDown()
        server.close()
        clients.forEach { it.close() }
    }
}

fun OutputStream.head(status: Int, vararg headers: String) {
    write("HTTP/1.1 $status X\r\n${headers.joinToString("") { "$it\r\n" }}Connection: close\r\n\r\n".toByteArray())
}

fun OutputStream.reply(status: Int = 200, body: ByteArray = ByteArray(0)) {
    head(status, "Content-Length: ${body.size}")
    write(body)
}
