package dev.terxminator.ssh

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.apache.sshd.server.SshServer
import org.apache.sshd.server.keyprovider.SimpleGeneratorHostKeyProvider
import org.apache.sshd.server.shell.ProcessShellFactory
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

/** Simula cortes de WiFi con un proxy que deja de transmitir sin cerrar los sockets. */
class SshLinkTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val hostKeys = MemoryHostKeys()
    private val connector = SshConnector(hostKeys, keepAliveSeconds = 1)
    private lateinit var server: SshServer
    private lateinit var proxy: FlakyProxy
    private lateinit var link: SshLink

    @Before fun start() {
        server = SshServer.setUpDefaultServer().apply {
            host = "127.0.0.1"
            port = 0
            keyPairProvider = SimpleGeneratorHostKeyProvider()
            setPasswordAuthenticator { _, password, _ -> password == "secreta" }
            shellFactory = ProcessShellFactory("/bin/sh", "/bin/sh")
            start()
        }
        proxy = FlakyProxy(server.port)
        runBlocking {
            try {
                connector.connect("127.0.0.1", proxy.port, "ana", credentials())
            } catch (e: SshFailure.HostKeyUnknown) {
                hostKeys.trust(e.key)
            }
        }
    }

    @After fun stop() {
        scope.cancel()
        proxy.close()
        server.stop(true)
    }

    private fun credentials() = SshCredentials.Password("secreta".toCharArray())

    private fun start(policy: ReconnectPolicy) {
        val profile = SshProfile(
            label = "p", host = "127.0.0.1", port = proxy.port, username = "ana", auth = ProfileAuth.Password,
        )
        link = SshLink(connector, profile, { credentials() }, scope, policy)
        link.start()
    }

    private suspend fun awaitConnected(timeoutMs: Long) = withTimeout(timeoutMs) {
        (link.state.first { it is LinkState.Connected } as LinkState.Connected).connection
    }

    private suspend fun awaitLost() = withTimeout(15_000) { link.state.first { it !is LinkState.Connected } }

    @Test fun `se recupera tras un corte mas largo que muchos intentos`() = runBlocking {
        start(ReconnectPolicy(initialDelayMs = 10, maxDelayMs = 20))
        awaitConnected(10_000)
        proxy.cut()
        awaitLost()
        delay(2_000) // decenas de intentos rechazados
        proxy.restore()
        awaitConnected(10_000)
        Unit
    }

    @Test fun `la vuelta de la red adelanta el reintento`() = runBlocking {
        start(ReconnectPolicy(initialDelayMs = 60_000, maxDelayMs = 60_000))
        awaitConnected(10_000)
        proxy.cut()
        withTimeout(15_000) { link.state.first { it is LinkState.WaitingToRetry } }
        proxy.restore()
        link.retryNow()
        awaitConnected(5_000)
        Unit
    }

    @Test fun `detecta el corte aunque haya un envio atascado`() = runBlocking {
        start(ReconnectPolicy(initialDelayMs = 10, maxDelayMs = 20))
        val shell = awaitConnected(10_000).openShell(TermSize(80, 24))
        proxy.cut()
        scope.launch { runCatching { while (true) shell.write(ByteArray(256 * 1024)) } }
        awaitLost()
        proxy.restore()
        awaitConnected(10_000)
        Unit
    }

    @Test fun `reconectar a mano sin red sigue intentandolo`() = runBlocking {
        start(ReconnectPolicy(initialDelayMs = 10, maxDelayMs = 20))
        awaitConnected(10_000)
        link.close()
        proxy.cut()
        link.start()
        delay(500)
        proxy.restore()
        awaitConnected(10_000)
        Unit
    }

    @Test fun `un primer fallo de red no se reintenta`() = runBlocking {
        proxy.cut()
        start(ReconnectPolicy(initialDelayMs = 10, maxDelayMs = 20))
        val end = withTimeout(10_000) { link.state.first { it is LinkState.Failed } }
        assertTrue((end as LinkState.Failed).failure is SshFailure.Network)
    }

    @Test fun `reconectar justo al fallar no se pierde`() = runBlocking {
        proxy.cut()
        val profile = SshProfile(
            label = "p", host = "127.0.0.1", port = proxy.port, username = "ana", auth = ProfileAuth.Password,
        )
        link = SshLink(connector, profile, { credentials() }, scope)
        // Unconfined: se ejecuta dentro de la propia publicación del fallo.
        scope.launch(Dispatchers.Unconfined) {
            link.state.first { it is LinkState.Failed }
            proxy.restore()
            link.start()
        }
        link.start()
        awaitConnected(10_000)
        Unit
    }

    private class MemoryHostKeys : HostKeyStore {
        private val entries = CopyOnWriteArrayList<HostKey>()
        override suspend fun find(host: String, port: Int) = entries.toList()
        override suspend fun trust(key: HostKey) { entries += key }
        override suspend fun forget(host: String, port: Int) = entries.clear()
    }

    /** [cut]: lo ya abierto enmudece para siempre y lo nuevo se rechaza. [restore]: admite conexiones. */
    private class FlakyProxy(private val target: Int) {
        private class Pair(val a: Socket, val b: Socket) { @Volatile var muted = false }

        private val loopback = InetAddress.getByName("127.0.0.1")
        private val pairs = CopyOnWriteArrayList<Pair>()
        @Volatile private var listener = listen(0)
        val port = listener.localPort

        private fun listen(port: Int): ServerSocket {
            val socket = ServerSocket()
            socket.reuseAddress = true
            socket.bind(java.net.InetSocketAddress(loopback, port))
            thread(isDaemon = true) {
                runCatching {
                    while (true) {
                        val pair = Pair(socket.accept(), Socket(loopback, target))
                        pairs += pair
                        pump(pair, pair.a, pair.b)
                        pump(pair, pair.b, pair.a)
                    }
                }
            }
            return socket
        }

        private fun pump(pair: Pair, from: Socket, to: Socket) = thread(isDaemon = true) {
            runCatching {
                val buffer = ByteArray(8192)
                while (true) {
                    val n = from.getInputStream().read(buffer)
                    while (pair.muted) Thread.sleep(50)
                    if (n < 0) break
                    to.getOutputStream().write(buffer, 0, n)
                }
            }
            if (!pair.muted) { runCatching { from.close() }; runCatching { to.close() } }
        }

        fun cut() { listener.close(); pairs.forEach { it.muted = true } }
        fun restore() { listener = listen(port) }
        fun close() { listener.close(); pairs.forEach { it.a.close(); it.b.close() } }
    }
}
