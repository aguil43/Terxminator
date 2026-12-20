package dev.terxminator.app

import dev.terxminator.session.SessionManager
import dev.terxminator.session.SessionState
import dev.terxminator.session.TerminalBackend
import dev.terxminator.session.TerminalSession
import dev.terxminator.session.ssh.SshTransport
import dev.terxminator.session.files
import dev.terxminator.session.local.HomeFiles
import dev.terxminator.session.local.LocalTransport
import dev.terxminator.session.local.PtyCommand
import dev.terxminator.session.local.PtyProcess
import dev.terxminator.session.ssh.hostKeys
import dev.terxminator.ssh.HostKey
import dev.terxminator.ssh.HostKeyStore
import dev.terxminator.ssh.LocalDirectory
import dev.terxminator.ssh.LocalFile
import dev.terxminator.ssh.LocalSource
import dev.terxminator.ssh.OnConflict
import dev.terxminator.ssh.ProfileAuth
import dev.terxminator.ssh.SshConnector
import dev.terxminator.ssh.SshCredentials
import dev.terxminator.ssh.SshFailure
import dev.terxminator.ssh.SshProfile
import dev.terxminator.ssh.TermSize
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.apache.sshd.common.file.virtualfs.VirtualFileSystemFactory
import org.apache.sshd.server.SshServer
import org.apache.sshd.server.keyprovider.SimpleGeneratorHostKeyProvider
import org.apache.sshd.server.shell.ProcessShellFactory
import org.apache.sshd.sftp.server.SftpSubsystemFactory
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors

/** Transferencias reales contra un servidor SFTP embebido. Requiere /bin/sh. */
class TransferManagerTest {
    @get:Rule val tmp = TemporaryFolder()

    private lateinit var server: SshServer
    private lateinit var remote: File
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val sessions = SessionManager({ _, _ -> SilentBackend }, scope)
    private val transfers = TransferManager(scope)

    @Before fun startServer() {
        remote = tmp.newFolder("remote")
        server = SshServer.setUpDefaultServer().apply {
            host = "127.0.0.1"
            port = 0
            keyPairProvider = SimpleGeneratorHostKeyProvider()
            setPasswordAuthenticator { _, _, _ -> true }
            shellFactory = ProcessShellFactory("/bin/sh", "/bin/sh")
            subsystemFactories = listOf(SftpSubsystemFactory())
            fileSystemFactory = VirtualFileSystemFactory(remote.toPath())
            start()
        }
    }

    @After fun tearDown() {
        scope.cancel()
        server.stop(true)
    }

    @Test fun `una subida llega completa y avisa al terminar`() = test {
        transfers.upload(connect(), "2 archivos", "/") { listOf(Source("a.txt", "uno"), Source("b.txt", "dos")) }
        assertEquals(Transfer.Status.Done("Subidos 2 archivos"), only().status)
        assertEquals("uno", File(remote, "a.txt").readText())
        assertEquals("dos", File(remote, "b.txt").readText())
    }

    @Test fun `una descarga llega completa y recuerda su carpeta`() = test {
        File(remote, "notas").mkdir()
        File(remote, "notas/a.txt").writeText("hola")
        val session = connect()
        val entry = session.files!!.openFiles().list("/notas").single()
        val target = tmp.newFolder("local")
        transfers.download(session, entry) { Directory(target) }
        val done = only()
        assertEquals(Transfer.Status.Done("Descargados 1 archivos"), done.status)
        assertEquals("/notas", done.remoteDir)
        assertEquals("hola", File(target, "a.txt").readText())
    }

    @Test fun `en una sesion local se importa y se exporta la carpeta personal`() = test {
        val home = tmp.newFolder("home")
        val session = sessions.open(LocalTransport.factory({ _, _ -> IdleProcess() }, COMMAND, HomeFiles(home)))
        session.state.first { it is SessionState.Online }

        transfers.upload(session, "1 archivos", "~") { listOf(Source("a.txt", "hola")) }
        val imported = only()
        assertEquals("Importación de 1 archivos", imported.label)
        assertEquals(Transfer.Status.Done("Importados 1 archivos"), imported.status)
        assertEquals("hola", File(home, "a.txt").readText())
        transfers.dismiss(imported.id)

        val target = tmp.newFolder("exportado")
        transfers.download(session, session.files!!.openFiles().list("~").single()) { Directory(target) }
        val exported = only()
        assertEquals(Transfer.Status.Done("Exportados 1 archivos"), exported.status)
        assertEquals("~", exported.remoteDir)
        assertEquals("hola", File(target, "a.txt").readText())
    }

    /** Sube a.txt, que ya existe, y b.txt; vuelve cuando la subida se detiene a preguntar. */
    private suspend fun conflicting(session: TerminalSession): Long {
        File(remote, "a.txt").writeText("original")
        transfers.upload(session, "2 archivos", "/") { listOf(Source("b.txt", "dos"), Source("a.txt", "nuevo")) }
        val waiting = transfers.transfers.first { it.single().status is Transfer.Status.Conflict }.single()
        assertEquals(Transfer.Status.Conflict(listOf("/a.txt")), waiting.status)
        assertFalse("no se sube nada antes de decidir", File(remote, "b.txt").exists())
        return waiting.id
    }

    @Test fun `un conflicto se puede omitir`() = test {
        transfers.resolve(conflicting(connect()), OnConflict.SKIP)
        assertEquals(Transfer.Status.Done("Subidos 1 archivos. Omitidos 1 que ya existían"), only().status)
        assertEquals("original", File(remote, "a.txt").readText())
        assertEquals("dos", File(remote, "b.txt").readText())
    }

    @Test fun `un conflicto se puede sobrescribir`() = test {
        transfers.resolve(conflicting(connect()), OnConflict.OVERWRITE)
        assertEquals(Transfer.Status.Done("Subidos 2 archivos"), only().status)
        assertEquals("nuevo", File(remote, "a.txt").readText())
    }

    @Test fun `un conflicto sin contestar deja pasar a otras y se puede cancelar`() = test {
        val session = connect()
        val waiting = conflicting(session)
        transfers.upload(session, "c.txt", "/") { listOf(Source("c.txt", "tres")) }
        val other = transfers.transfers.value.last().id
        assertEquals(Transfer.Status.Done("Subidos 1 archivos"), finished(other).status)
        transfers.cancel(waiting)
        assertEquals(Transfer.Status.Cancelled, finished(waiting).status)
        assertEquals("original", File(remote, "a.txt").readText())
        assertFalse(File(remote, "b.txt").exists())
    }

    @Test fun `van de una en una y cancelar la primera deja paso a la siguiente`() = test {
        val session = connect()
        val endless = Endless()
        transfers.upload(session, "enorme", "/") { listOf(endless) }
        transfers.upload(session, "b.txt", "/") { listOf(Source("b.txt", "dos")) }
        transfers.transfers.first { list -> (list[0].status as? Transfer.Status.Running)?.file == endless.name }
        assertEquals(Transfer.Status.Queued, transfers.transfers.value[1].status)

        val (first, second) = transfers.transfers.value.map { it.id }
        transfers.cancel(first)
        assertEquals(Transfer.Status.Done("Subidos 1 archivos"), finished(second).status)
        assertEquals(Transfer.Status.Cancelled, finished(first).status)
        assertFalse("no debe quedar a medias", File(remote, endless.name).exists())
    }

    @Test fun `cancelar antes de que empiece tambien la da por terminada`() = test {
        val session = connect()
        val executor = Executors.newSingleThreadExecutor()
        val gate = CountDownLatch(1)
        executor.execute { gate.await() }
        val delayed = TransferManager(CoroutineScope(SupervisorJob() + executor.asCoroutineDispatcher()))
        try {
            delayed.upload(session, "a.txt", "/") { listOf(Source("a.txt", "uno")) }
            delayed.cancel(delayed.transfers.value.single().id)
            gate.countDown()
            val ended = delayed.transfers.first { it.single().finished }.single()
            assertEquals(Transfer.Status.Cancelled, ended.status)
            assertFalse(File(remote, "a.txt").exists())
            delayed.dismiss(ended.id)
            assertTrue(delayed.transfers.value.isEmpty())
        } finally {
            gate.countDown()
            executor.shutdown()
        }
    }

    @Test fun `cerrar la sesion cancela lo suyo y solo se quita lo terminado`() = test {
        val session = connect()
        transfers.upload(session, "enorme", "/") { listOf(Endless()) }
        val running = transfers.transfers.first { it.single().status is Transfer.Status.Running }.single()
        transfers.dismiss(running.id)
        assertEquals(1, transfers.transfers.value.size)
        transfers.cancelSession(session.id)
        assertEquals(Transfer.Status.Cancelled, only().status)
        transfers.dismiss(running.id)
        assertTrue(transfers.transfers.value.isEmpty())
    }

    private suspend fun finished(id: Long) =
        transfers.transfers.first { list -> list.any { it.id == id && it.finished } }.first { it.id == id }

    private suspend fun only() = finished(transfers.transfers.value.single().id)

    private suspend fun connect(): TerminalSession {
        val profile = SshProfile(
            label = "pruebas", host = "127.0.0.1", port = server.port, username = "ana", auth = ProfileAuth.Password,
        )
        val hostKeys = MemoryHostKeys()
        val session = sessions.open(
            SshTransport.factory(SshConnector(hostKeys), profile, hostKeys) {
                SshCredentials.Password("secreta".toCharArray())
            },
        )
        val unknown = session.state.first { it is SessionState.Failed } as SessionState.Failed
        session.hostKeys!!.trust(unknown.cause as SshFailure.HostKeyUnknown)
        session.state.first { it is SessionState.Online }
        return session
    }

    private fun test(block: suspend () -> Unit) = runBlocking { withTimeout(30_000) { block() } }

    /** Una shell que no hace nada hasta que la cierran. */
    private class IdleProcess : PtyProcess {
        private val closed = CountDownLatch(1)
        override fun read(buffer: ByteArray): Int { closed.await(); return -1 }
        override fun write(data: ByteArray) = Unit
        override fun resize(size: TermSize) = Unit
        override fun waitFor() = 0
        override fun close() = closed.countDown()
    }

    private object SilentBackend : TerminalBackend {
        override fun feed(data: ByteArray) = Unit
        override fun close() = Unit
    }

    private class Source(override val name: String, private val text: String) : LocalSource {
        override val isDirectory = false
        override val size = text.length.toLong()
        override fun children() = emptyList<LocalSource>()
        override fun open(): InputStream = ByteArrayInputStream(text.toByteArray())
    }

    /** No termina nunca: solo se sale cancelando. */
    private class Endless : LocalSource {
        override val name = "enorme.bin"
        override val isDirectory = false
        override val size = Long.MAX_VALUE
        override fun children() = emptyList<LocalSource>()
        override fun open() = object : InputStream() {
            override fun read() = 0
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                Thread.sleep(5) // para no llenar el disco
                return minOf(len, 1024)
            }
        }
    }

    private class Directory(private val dir: File) : LocalDirectory {
        override fun directory(name: String) = Directory(File(dir, name).apply { mkdirs() })
        override fun createFile(name: String) = object : LocalFile {
            private val file = File(dir, name)
            override fun open() = file.outputStream()
            override fun delete() { file.delete() }
        }
    }

    private class MemoryHostKeys : HostKeyStore {
        private val keys = CopyOnWriteArrayList<HostKey>()
        override suspend fun find(host: String, port: Int) = keys.toList()
        override suspend fun trust(key: HostKey) { keys += key }
        override suspend fun forget(host: String, port: Int) = keys.clear()
    }

    private companion object { val COMMAND = PtyCommand("sh", listOf("sh"), emptyMap(), "/") }
}
