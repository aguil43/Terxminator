package dev.terxminator.aurx

import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.rules.Timeout
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.net.ServerSocket
import java.net.URL
import java.net.UnknownHostException
import java.security.cert.Certificate
import java.util.concurrent.TimeUnit
import javax.net.ssl.HttpsURLConnection
import kotlin.concurrent.thread

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [31])
class HttpsTest {
    @get:Rule val folder = TemporaryFolder()
    @get:Rule val timeout: Timeout = Timeout(60, TimeUnit.SECONDS)

    private val tablet by lazy {
        Tablet(folder.newFolder()).apply { publish(files = mapOf("a" to "uno"), version = VERSION) }
    }
    private val server by lazy { TestServer(certificate, tablet.repo) }
    private val cli by lazy { tablet.engine(certificate.https()).first }

    @After
    fun stop() = server.close()

    private fun search(index: String = server.index, cli: AurxCli = this.cli) =
        tablet.run("search", "--index", index, cli = cli)

    private fun install(io: RecordingIo = RecordingIo(), cli: AurxCli = this.cli) =
        tablet.run("install", "demo", "--index", server.index, io = io, cli = cli)

    private fun assertFails(code: Int, message: String, result: Tablet.Result) {
        assertEquals(result.all, code, result.code)
        assertTrue(result.all, message in result.all)
    }

    private fun assertNothingInstalled() {
        assertFalse(tablet.exists("a"))
        tablet.assertSettled()
        assertEquals("No hay ningún paquete instalado.\n", tablet.run("list", cli = cli).out)
    }

    private val packagePath = "/repo/packages/demo-1.0.0%2B1.zip"
    private val zip by lazy { File(tablet.repo, "packages/demo-$VERSION.zip").readBytes() }

    @Test
    fun searchesAndInstallsFromTheNetwork() {
        val found = search()
        assertEquals(found.all, Exit.OK, found.code)
        assertTrue(found.out, "demo $VERSION-1" in found.out)
        val installed = install()
        assertEquals(installed.all, Exit.OK, installed.code)
        assertEquals("uno", tablet.read("a"))
        assertEquals("", installed.err)
        // Codificada, sin comprimir, sin datos del equipo y sin guardar el serial.
        val last = server.requests.last()
        assertTrue(last, last.startsWith("GET $packagePath HTTP/1.1"))
        for (header in listOf("User-Agent: aurx\r\n", "Accept-Encoding: identity\r\n")) assertTrue(last, header in last)
        assertFalse(File(tablet.state, "repos.json").exists())
    }

    @Test
    fun theDefaultRepositoryNeedsNoOptionsAndKeepsItsSerial() {
        val cli = tablet.engine(certificate.https(), server.index).first
        val installed = tablet.run("install", "demo", cli = cli)
        assertEquals(installed.all, Exit.OK, installed.code)
        assertEquals("uno", tablet.read("a"))
        assertEquals("""{"piloto":1}""", File(tablet.state, "repos.json").readText())
        server.routes["/repo/index.json"] = { it.reply(404) }
        assertFails(Exit.ERROR, "No existe el índice: ${server.index}", tablet.run("search", cli = cli))
        // Lo instalado no necesita la red.
        server.requests.clear()
        assertEquals(Exit.OK, tablet.run("verify", cli = cli).code)
        assertEquals(Exit.OK, tablet.run("remove", "demo", cli = cli).code)
        assertTrue(server.requests.isEmpty())
    }

    @Test
    fun followsRedirectsThatStayInHttps() {
        server.routes["/repo/index.json"] = { it.head(302, "Location: ../cdn/1?token=a%2Fb&x=1") }
        server.routes["/cdn/1?token=a%2Fb&x=1"] = { it.head(307, "Location: ${server.base}/cdn/2") }
        server.routes["/cdn/2"] = { it.reply(body = File(tablet.repo, "index.json").readBytes()) }
        // El resto se sigue pidiendo junto a la URL que dio el usuario.
        assertEquals(Exit.OK, search().code)
        assertTrue(server.requests.last().startsWith("GET /repo/index.json.sig "))
    }

    @Test
    fun refusesRedirectsOutOfHttpsAndLoops() {
        for (location in listOf("http://127.0.0.1/repo/index.json", "ftp://127.0.0.1/index.json")) {
            server.routes["/repo/index.json"] = { it.head(302, "Location: $location") }
            assertFails(Exit.ERROR, "redirige fuera de HTTPS", search())
        }
        server.routes["/repo/index.json"] = { it.head(302) }
        assertFails(Exit.ERROR, "sin destino", search())
        server.routes["/repo/index.json"] = { it.head(302, "Location: /a b\u001b[31m") }
        val invalid = search()
        assertFails(Exit.ERROR, "redirección no válida", invalid)
        assertFalse('\u001b' in invalid.all)
        server.requests.clear()
        server.routes["/repo/index.json"] = { it.head(301, "Location: /repo/index.json") }
        assertFails(Exit.ERROR, "demasiadas redirecciones", search())
        assertEquals(6, server.requests.size) // la primera y cinco redirecciones
    }

    @Test
    fun eachMissingPieceHasItsCode() {
        server.routes["/repo/index.json"] = { it.reply(404) }
        assertFails(Exit.ERROR, "No existe el índice: ${server.index}", search())
        server.routes.clear()
        server.routes["/repo/index.json.sig"] = { it.reply(404) }
        assertFails(Exit.UNTRUSTED, "Falta la firma", search())
        server.routes.clear()
        server.routes[packagePath] = { it.reply(404) }
        assertFails(Exit.ERROR, "No se encuentra el paquete", install())
        assertNothingInstalled()
    }

    @Test
    fun otherStatusCodesAreErrors() {
        server.routes["/repo/index.json"] = { it.reply(500, "\u001b]0;mal\u0007".toByteArray()) }
        val result = search()
        assertFails(Exit.ERROR, "respondió HTTP 500", result)
        assertFalse('\u001b' in result.all)
        server.routes["/repo/index.json"] = { it.write("hola\r\n\r\n".toByteArray()) }
        assertFails(Exit.ERROR, "No se pudo descargar", search())
    }

    @Test
    fun aDownloadCutShortIsANetworkError() {
        val index = File(tablet.repo, "index.json").readBytes()
        server.routes["/repo/index.json"] = { it.head(200, "Content-Length: ${index.size}"); it.write(index, 0, 10) }
        assertFails(Exit.ERROR, "la descarga se cortó", search())
        server.routes.clear()
        server.routes[packagePath] = { it.head(200, "Content-Length: ${zip.size}"); it.write(zip, 0, zip.size / 2) }
        assertFails(Exit.ERROR, "la descarga se cortó", install())
        server.routes[packagePath] = {
            it.head(200, "Transfer-Encoding: chunked")
            it.write("${Integer.toHexString(10)}\r\n".toByteArray())
            it.write(zip, 0, 10)
            it.write("\r\n".toByteArray())
        }
        assertFails(Exit.ERROR, "la descarga se cortó", install())
        assertNothingInstalled()
    }

    @Test
    fun anAnnouncedExcessIsNotDownloaded() {
        server.routes["/repo/index.json"] = { it.head(200, "Content-Length: ${MAX_INDEX + 1}"); server.stall(it) }
        assertFails(Exit.ERROR, "demasiado grande", search())
        server.routes.clear()
        server.routes["/repo/index.json.sig"] = { it.head(200, "Content-Length: ${MAX_LINE_FILE + 1}") }
        assertFails(Exit.ERROR, "demasiado grande", search())
        server.routes.clear()
        server.routes[packagePath] = { it.head(200, "Content-Length: ${zip.size + 1}") }
        assertFails(Exit.UNTRUSTED, "no tiene el tamaño", install())
        assertNothingInstalled()
    }

    @Test
    fun anExcessWithoutLengthIsCutWhileReading() {
        server.routes["/repo/index.json.sig"] = { it.head(200); it.write(ByteArray(MAX_LINE_FILE + 1)) }
        assertFails(Exit.ERROR, "demasiado grande", search())
        server.routes.clear()
        server.routes[packagePath] = { it.head(200); it.write(zip); it.write(0) }
        assertFails(Exit.UNTRUSTED, "no tiene el tamaño", install())
        assertNothingInstalled()
    }

    @Test
    fun aCompressedReplyIsRefused() {
        server.routes["/repo/index.json"] = { it.head(200, "Content-Encoding: gzip") }
        assertFails(Exit.ERROR, "comprimida", search())
    }

    @Test
    fun theSignatureStillRules() {
        File(tablet.repo, "index.json").appendText(" ")
        assertFails(Exit.UNTRUSTED, "no es válida", search())
    }

    @Test
    fun theCertificateMustBeTrustedAndMatchTheName() {
        // Con las conexiones de verdad, un certificado autofirmado no vale.
        assertFails(Exit.ERROR, "no hay conexión segura", search(cli = tablet.engine().first))
        TestServer(otherName, tablet.repo).use {
            assertFails(Exit.ERROR, "No se pudo descargar", search(it.index, tablet.engine(otherName.https()).first))
            assertTrue(it.requests.isEmpty())
        }
    }

    @Test
    fun aSilentServerTimesOut() {
        val cli = tablet.engine(certificate.https(readTimeout = 300)).first
        server.routes["/repo/index.json"] = server::stall
        assertFails(Exit.ERROR, "tarda demasiado", search(cli = cli))
        server.routes.clear()
        server.routes[packagePath] = { it.head(200, "Content-Length: ${zip.size}"); server.stall(it) }
        assertFails(Exit.ERROR, "tarda demasiado", install(cli = cli))
        assertNothingInstalled()
    }

    @Test
    fun aServerThatIsNotThereIsReported() {
        val port = ServerSocket(0).use { it.localPort }
        assertFails(Exit.ERROR, "no se pudo conectar", search("https://127.0.0.1:$port/index.json"))
        // Sin consultar ningún DNS de verdad.
        val offline = tablet.engine(Https { UnreachableConnection(it) }).first
        assertFails(Exit.ERROR, "no se encuentra el servidor", search(cli = offline))
    }

    private class UnreachableConnection(url: URL) : HttpsURLConnection(url) {
        override fun getResponseCode(): Int = throw UnknownHostException()
        override fun connect() = Unit
        override fun disconnect() = Unit
        override fun usingProxy() = false
        override fun getCipherSuite() = ""
        override fun getLocalCertificates(): Array<Certificate>? = null
        override fun getServerCertificates(): Array<Certificate> = emptyArray()
    }

    /** El cliente se va con la descarga parada: el trabajo acaba enseguida y suelta el cerrojo. */
    private fun assertCancels(path: String, reply: (java.io.OutputStream) -> Unit) {
        val cli = tablet.engine(certificate.https(readTimeout = 40_000)).first
        server.routes[path] = reply
        val client = PipedOutputStream()
        val input = PipedInputStream(client)
        client.write(request("install", "demo", "--index", server.index))
        val output = ByteArrayOutputStream()
        val work = thread { serveAurx(input, output, closeInput = {}) { r, io -> cli.run(r.args, tablet.root, io) } }
        server.awaitStall()
        Thread.sleep(200) // que el cliente llegue a bloquearse leyendo
        client.close() // Ctrl+C
        work.join(5_000)
        assertFalse("la descarga sigue bloqueada", work.isAlive)
        assertEquals(0, output.size())
        tablet.assertSettled()
        assertEquals("No hay ningún paquete instalado.\n", tablet.run("list", cli = cli).out)
    }

    @Test
    fun cancellingCutsABlockedBody() = assertCancels(packagePath) {
        it.head(200, "Content-Length: ${zip.size}")
        it.write(zip, 0, 10)
        server.stall(it)
    }

    @Test
    fun cancellingCutsTheWaitForAReply() = assertCancels(packagePath, server::stall)

    @Test
    fun aSlowDownloadShowsItsProgressAndErasesIt() {
        var now = 0L
        tablet.nanos = { now.also { now += 2_000_000_000 } }
        val io = RecordingIo()
        assertEquals(Exit.OK, install(io).code)
        assertEquals(listOf("Descargando demo: 100 % de ${zip.size} B", ""), io.status)
        assertArrayEquals("uno".toByteArray(), tablet.file("a").readBytes())
    }

    @Test
    fun theProgressIsErasedWhenTheDownloadFails() {
        var now = 0L
        tablet.nanos = { now.also { now += 2_000_000_000 } }
        server.routes[packagePath] = { it.head(200, "Content-Length: ${zip.size}"); it.write(zip, 0, zip.size / 2) }
        val io = RecordingIo()
        assertFails(Exit.ERROR, "la descarga se cortó", install(io))
        assertEquals("", io.status.last())
        assertTrue(io.status.size >= 2)
    }

    @Test
    fun aQuickOrUnattendedDownloadShowsNothing() {
        val quick = RecordingIo()
        tablet.nanos = { 0 }
        assertEquals(Exit.OK, install(quick).code)
        tablet.run("remove", "demo", cli = cli)
        var now = 0L
        tablet.nanos = { now.also { now += 2_000_000_000 } }
        val unattended = RecordingIo(interactive = false)
        assertEquals(Exit.OK, install(unattended).code)
        assertEquals(emptyList<String>(), quick.status + unattended.status)
    }

    private companion object {
        const val VERSION = "1.0.0+1"
        val certificate by lazy { TestCertificate("ip:127.0.0.1") }
        val otherName by lazy { TestCertificate("dns:otro.example") }
    }
}
