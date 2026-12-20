package dev.terxminator.session.ssh

import dev.terxminator.session.SessionManager
import dev.terxminator.session.SessionState
import dev.terxminator.session.TerminalBackend
import dev.terxminator.session.TerminalSession
import dev.terxminator.session.files
import dev.terxminator.ssh.HostKey
import dev.terxminator.ssh.HostKeyStore
import dev.terxminator.ssh.ProfileAuth
import dev.terxminator.ssh.SshConnector
import dev.terxminator.ssh.SshCredentials
import dev.terxminator.ssh.SshFailure
import dev.terxminator.ssh.SshProfile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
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
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** Sesión completa (TerminalSession + SshTransport) contra un servidor SSH embebido. Requiere /bin/sh. */
class SshTransportTest {
    @get:Rule val tmp = TemporaryFolder()

    private lateinit var server: SshServer
    private val hostKeys = MemoryHostKeys()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val manager = SessionManager(backendFactory = ::RecordingBackend, scope = scope)

    @Before fun startServer() {
        val remoteRoot = tmp.newFolder("remote")
        File(remoteRoot, "notas.txt").writeText("hola")
        server = SshServer.setUpDefaultServer().apply {
            host = "127.0.0.1"
            port = 0
            keyPairProvider = SimpleGeneratorHostKeyProvider()
            setPasswordAuthenticator { user, password, _ -> user == "ana" && password == "secreta" }
            shellFactory = ProcessShellFactory("/bin/sh", "/bin/sh")
            subsystemFactories = listOf(SftpSubsystemFactory())
            fileSystemFactory = VirtualFileSystemFactory(remoteRoot.toPath())
            start()
        }
    }

    @After fun tearDown() {
        scope.cancel()
        server.stop(true)
    }

    private fun open(): TerminalSession {
        val profile = SshProfile(
            label = "pruebas", host = "127.0.0.1", port = server.port, username = "ana",
            auth = ProfileAuth.Password,
        )
        return manager.open(
            SshTransport.factory(SshConnector(hostKeys), profile, hostKeys) {
                SshCredentials.Password("secreta".toCharArray())
            },
        )
    }

    @Test fun `una sesion SSH confirma la huella, ejecuta, ofrece archivos y termina con su codigo`() = test {
        // Sin comando inicial: este servidor no tiene PTY y no convierte en salto de línea el \r
        // con que la sesión lo termina. Su orden lo comprueba TerminalSessionTest.
        val session = open()
        assertEquals("pruebas", session.title)
        assertEquals("ana@127.0.0.1:${server.port}", session.subtitle)

        val unknown = session.awaitState<SessionState.Failed>().cause as SshFailure.HostKeyUnknown
        session.hostKeys!!.trust(unknown)
        session.awaitState<SessionState.Online>()

        val backend = session.backend as RecordingBackend
        backend.type("echo $((6*7))\n")
        withTimeout(TIMEOUT) { backend.output.first { "42" in it } }

        val sftp = session.files!!.openFiles()
        assertTrue(sftp.list(sftp.home()).any { it.name == "notas.txt" })

        backend.type("exit 7\n")
        assertEquals(SessionState.Ended(7), session.awaitState<SessionState.Ended>())
    }

    @Test fun `una clave cambiada bloquea hasta olvidar la anterior`() = test {
        val first = open()
        first.hostKeys!!.trust(first.awaitState<SessionState.Failed>().cause as SshFailure.HostKeyUnknown)
        first.awaitState<SessionState.Online>()
        manager.close(first.id)

        hostKeys.keys.replaceAll { it.copy(blob = "AAAA") }
        val second = open()
        assertTrue(second.awaitState<SessionState.Failed>().cause is SshFailure.HostKeyChanged)

        second.hostKeys!!.forgetHostKey()
        withTimeout(TIMEOUT) {
            second.state.first { (it as? SessionState.Failed)?.cause is SshFailure.HostKeyUnknown }
        }
    }

    private fun test(block: suspend () -> Unit) = runBlocking { withTimeout(TIMEOUT * 4) { block() } }

    private suspend inline fun <reified T : SessionState> TerminalSession.awaitState(): T =
        withTimeout(TIMEOUT) { state.first { it is T } as T }

    private class RecordingBackend(
        private val onInput: (ByteArray) -> Unit,
        @Suppress("unused") onResize: (dev.terxminator.ssh.TermSize) -> Unit,
    ) : TerminalBackend {
        val output = MutableStateFlow("")
        fun type(text: String) = onInput(text.toByteArray())
        override fun feed(data: ByteArray) { output.value += data.toString(Charsets.UTF_8) }
        override fun close() = Unit
    }

    private class MemoryHostKeys : HostKeyStore {
        val keys = java.util.concurrent.CopyOnWriteArrayList<HostKey>()
        override suspend fun find(host: String, port: Int) = keys.filter { it.host == host && it.port == port }
        override suspend fun trust(key: HostKey) { keys += key }
        override suspend fun forget(host: String, port: Int) { keys.removeAll { it.host == host && it.port == port } }
    }

    private companion object { const val TIMEOUT = 10_000L }
}
