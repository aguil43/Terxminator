package dev.terxminator.session

import dev.terxminator.ssh.TermSize
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class TerminalSessionTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val transport = FakeTransport()
    private lateinit var backend: FakeBackend
    private lateinit var session: TerminalSession

    @After
    fun tearDown() = scope.cancel()

    private fun open(): TerminalSession = TerminalSession(
        id = 1,
        transportFactory = { transport },
        backendFactory = { onInput, onResize -> FakeBackend(onInput, onResize).also { backend = it } },
        parentScope = scope,
    ).also { session = it }

    @Test
    fun startsTheTransportAndRunsTheStartupCommandBeforeTyping() = test {
        transport.startupCommand = "tmux new -A -s main"
        val session = open()
        assertEquals(1, transport.starts)
        val channel = transport.connect()
        session.awaitState<SessionState.Online>()

        backend.type("ls\r")
        assertEquals("tmux new -A -s main\r", channel.nextWrite())
        assertEquals("ls\r", channel.nextWrite())
    }

    @Test
    fun keepsTheOrderOfManyKeystrokes() = test {
        open()
        val channel = transport.connect()
        session.awaitState<SessionState.Online>()

        val keys = (1..200).map { "k$it" }
        keys.forEach(backend::type)
        assertEquals(keys, keys.map { channel.nextWrite() })
    }

    @Test
    fun discardsWhatIsTypedWithoutAShell() = test {
        open()
        backend.type("rm -rf ~\r") // todavía conectando
        val channel = transport.connect()
        session.awaitState<SessionState.Online>()

        backend.type("a")
        assertEquals("a", channel.nextWrite())
    }

    @Test
    fun opensTheShellWithTheLastSizeAndForwardsResizes() = test {
        open()
        backend.resize(TermSize(120, 40))
        val channel = transport.connect()
        session.awaitState<SessionState.Online>()
        assertEquals(TermSize(120, 40), channel.openedWith)

        backend.resize(TermSize(90, 30))
        assertEquals(TermSize(90, 30), withTimeout(TIMEOUT) { channel.resizes.receive() })
    }

    @Test
    fun groupsABurstOfResizesIntoTheLastOne() = test {
        open()
        val channel = transport.connect()
        session.awaitState<SessionState.Online>()

        (30 downTo 10).forEach { backend.resize(TermSize(100, it)) }
        assertEquals(TermSize(100, 10), withTimeout(TIMEOUT) { channel.resizes.receive() })
        delay(300)
        assertTrue(channel.resizes.tryReceive().isFailure)
    }

    @Test
    fun doesNotRepeatTheSizeTheShellWasOpenedWith() = test {
        open()
        val channel = transport.connect()
        session.awaitState<SessionState.Online>()
        delay(300)
        assertTrue(channel.resizes.tryReceive().isFailure)
    }

    @Test
    fun deliversOutputToTheEmulator() = test {
        open()
        val channel = transport.connect()
        session.awaitState<SessionState.Online>()

        channel.output.send("hola".toByteArray())
        withTimeout(TIMEOUT) { backend.fed.first { it == "hola" } }
    }

    @Test
    fun anExitEndsTheSessionAndClosesTheTransport() = test {
        val session = open()
        val channel = transport.connect()
        session.awaitState<SessionState.Online>()

        channel.exit(3)
        assertEquals(SessionState.Ended(3), session.awaitState<SessionState.Ended>())
        withTimeout(TIMEOUT) { transport.closes.first { it == 1 } }
        assertTrue(channel.closed)
    }

    @Test
    fun aLostTransportIsNotAnExitAndReconnects() = test {
        val session = open()
        val channel = transport.connect()
        session.awaitState<SessionState.Online>()

        channel.endpoint.alive = false
        channel.exit(null)
        transport.state.value = TransportState.WaitingToRetry(1, 1_000, "Conexión perdida")
        val reconnecting = session.awaitState<SessionState.Reconnecting>()
        assertEquals("Conexión perdida", reconnecting.cause)

        // Al reconectar, sigue mostrando «Reconectando» hasta tener shell; después, una shell nueva.
        transport.state.value = TransportState.Connecting
        assertTrue(session.state.value is SessionState.Reconnecting)
        val second = transport.connect()
        session.awaitState<SessionState.Online>()
        backend.type("x")
        assertEquals("x", second.nextWrite())
        assertEquals(0, transport.closes.value)
    }

    @Test
    fun aFailureOfTheTransportReachesTheSessionWithItsCause() = test {
        val session = open()
        val cause = IOException("Autenticación rechazada")
        transport.state.value = TransportState.Failed(cause)
        assertSame(cause, session.awaitState<SessionState.Failed>().cause)

        session.reconnect()
        assertEquals(2, transport.starts)
    }

    @Test
    fun closingClosesTransportAndEmulator() = test {
        val session = open()
        transport.connect()
        session.awaitState<SessionState.Online>()

        session.close()
        assertEquals(1, transport.closes.value)
        assertTrue(backend.closed)
    }

    // --- Dobles ------------------------------------------------------------------------------

    private fun test(block: suspend () -> Unit) = runBlocking { withTimeout(TIMEOUT * 5) { block() } }

    private suspend inline fun <reified T : SessionState> TerminalSession.awaitState(): T =
        withTimeout(TIMEOUT) { state.first { it is T } as T }

    private inner class FakeTransport : TerminalTransport {
        override val title = "prueba"
        override val subtitle = "yo@equipo:22"
        override var startupCommand: String? = null
        override val state = MutableStateFlow<TransportState>(TransportState.Idle)
        var starts = 0
        val closes = MutableStateFlow(0)

        override fun start() { starts++ }
        override fun retryNow() = Unit
        override suspend fun close() {
            closes.value++
            state.value = TransportState.Idle
        }

        /** Simula una conexión correcta y espera a que la sesión abra su shell. */
        suspend fun connect(): FakeChannel {
            val endpoint = FakeEndpoint()
            state.value = TransportState.Ready(endpoint)
            return withTimeout(TIMEOUT) { endpoint.opened.receive() }
        }
    }

    private class FakeEndpoint : TerminalEndpoint {
        @Volatile var alive = true
        override val isAlive get() = alive
        val opened = Channel<FakeChannel>(Channel.UNLIMITED)

        override suspend fun openChannel(size: TermSize): TerminalChannel =
            FakeChannel(this, size).also { opened.send(it) }
    }

    private class FakeChannel(val endpoint: FakeEndpoint, val openedWith: TermSize) : TerminalChannel {
        val output = Channel<ByteArray>(Channel.UNLIMITED)
        val writes = Channel<String>(Channel.UNLIMITED)
        val resizes = Channel<TermSize>(Channel.UNLIMITED)
        private val exitStatus = Channel<Int?>(1)
        @Volatile var closed = false

        fun exit(status: Int?) {
            exitStatus.trySend(status)
            output.close()
        }

        suspend fun nextWrite() = withTimeout(TIMEOUT) { writes.receive() }

        override suspend fun pump(onOutput: (ByteArray) -> Unit): Int? {
            for (data in output) onOutput(data)
            return exitStatus.receive()
        }

        override suspend fun write(data: ByteArray) { writes.send(data.toString(Charsets.UTF_8)) }
        override suspend fun resize(size: TermSize) { resizes.send(size) }
        override suspend fun close() { closed = true }
    }

    private class FakeBackend(
        private val onInput: (ByteArray) -> Unit,
        private val onResize: (TermSize) -> Unit,
    ) : TerminalBackend {
        val fed = MutableStateFlow("")
        @Volatile var closed = false

        fun type(text: String) = onInput(text.toByteArray())
        fun resize(size: TermSize) = onResize(size)

        override fun feed(data: ByteArray) { fed.value += data.toString(Charsets.UTF_8) }
        override fun close() { closed = true }
    }

    private companion object { const val TIMEOUT = 5_000L }
}
