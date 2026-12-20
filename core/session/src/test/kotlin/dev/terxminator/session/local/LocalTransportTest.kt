package dev.terxminator.session.local

import dev.terxminator.session.SessionManager
import dev.terxminator.session.SessionState
import dev.terxminator.session.TerminalBackend
import dev.terxminator.session.TerminalSession
import dev.terxminator.session.files
import dev.terxminator.ssh.TermSize
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/** Una sesión completa sobre una PTY simulada que bloquea el hilo, como la de verdad. */
class LocalTransportTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val launched = LinkedBlockingQueue<FakeProcess>()
    @Volatile private var failure: IOException? = null
    private val launcher = PtyLauncher { command, size ->
        assertEquals(COMMAND, command)
        failure?.let { throw it }
        FakeProcess(size).also { launched += it }
    }
    private val files = HomeFiles(File("/tmp"))
    private lateinit var backend: FakeBackend
    private val manager = SessionManager({ onInput, onResize -> FakeBackend(onInput, onResize).also { backend = it } }, scope)

    @After
    fun tearDown() = scope.cancel()

    private fun open() = manager.open(LocalTransport.factory(launcher, COMMAND, files))

    private fun nextProcess() = checkNotNull(launched.poll(TIMEOUT, TimeUnit.MILLISECONDS)) { "No arrancó nada" }

    private suspend inline fun <reified T : SessionState> TerminalSession.awaitState(): T =
        withTimeout(TIMEOUT) { state.first { it is T } as T }

    @Test
    fun runsWithoutConnectingAndOffersTheHomeFolder() = runBlocking {
        val session = open()
        session.awaitState<SessionState.Online>()
        assertEquals(TermSize(80, 24), nextProcess().openedWith)
        assertSame(files, session.files!!.openFiles())
    }

    @Test
    fun carriesInputOutputAndSizeInOrder() = runBlocking {
        val session = open()
        val process = nextProcess()
        session.awaitState<SessionState.Online>()

        val keys = (1..100).map { "k$it" }
        keys.forEach { backend.onInput(it.toByteArray()) }
        assertEquals(keys, keys.map { process.writes.poll(TIMEOUT, TimeUnit.MILLISECONDS) })

        process.output += "hola ".toByteArray()
        process.output += "ñ".toByteArray()
        withTimeout(TIMEOUT) { backend.fed.first { it == "hola ñ" } }

        backend.onResize(TermSize(100, 30))
        assertEquals(TermSize(100, 30), process.resizes.poll(TIMEOUT, TimeUnit.MILLISECONDS))
    }

    @Test
    fun exitEndsTheSessionWithItsStatus() = runBlocking {
        val session = open()
        val process = nextProcess()
        process.exit(7)
        assertEquals(SessionState.Ended(7), session.awaitState<SessionState.Ended>())
    }

    @Test
    fun aShellThatCannotStartShowsTheReasonAndCanBeRetried() = runBlocking {
        failure = IOException("No se pudo abrir la shell")
        val session = open()
        assertEquals("No se pudo abrir la shell", session.awaitState<SessionState.Failed>().message)

        failure = null
        withTimeout(TIMEOUT) {
            while (session.state.value !is SessionState.Online) {
                session.reconnect() // el transporte se cierra en segundo plano tras el fallo
                kotlinx.coroutines.delay(10)
            }
        }
        assertEquals(1, launched.size)
    }

    @Test
    fun closingTheSessionEndsABlockedProcess() = runBlocking {
        val session = open()
        val process = nextProcess()
        session.awaitState<SessionState.Online>()
        manager.close(session.id)
        assertTrue(process.closed.await(TIMEOUT, TimeUnit.MILLISECONDS))
        withTimeout(TIMEOUT) { backend.closed.first { it } }
        Unit
    }

    @Test
    fun losingAndRecoveringTheNetworkDoesNotAffectIt() = runBlocking {
        val session = open()
        nextProcess()
        session.awaitState<SessionState.Online>()
        manager.onNetworkAvailable()
        session.reconnect()
        kotlinx.coroutines.delay(100)
        assertEquals(SessionState.Online, session.state.value)
        assertTrue(launched.isEmpty())
    }

    private class FakeBackend(val onInput: (ByteArray) -> Unit, val onResize: (TermSize) -> Unit) : TerminalBackend {
        val fed = MutableStateFlow("")
        val closed = MutableStateFlow(false)
        override fun feed(data: ByteArray) = fed.update { it + data.toString(Charsets.UTF_8) }
        override fun close() { closed.value = true }
    }

    private class FakeProcess(val openedWith: TermSize) : PtyProcess {
        val output = LinkedBlockingQueue<ByteArray>()
        val writes = LinkedBlockingQueue<String>()
        val resizes = LinkedBlockingQueue<TermSize>()
        val closed = CountDownLatch(1)
        @Volatile private var status = 129

        fun exit(code: Int) {
            status = code
            output += END
        }

        override fun read(buffer: ByteArray): Int {
            val data = output.take()
            if (data === END) return -1
            data.copyInto(buffer)
            return data.size
        }

        override fun write(data: ByteArray) { writes += data.toString(Charsets.UTF_8) }
        override fun resize(size: TermSize) { resizes += size }
        override fun waitFor() = status
        override fun close() {
            output += END
            closed.countDown()
        }
    }

    private companion object {
        const val TIMEOUT = 5_000L
        val END = ByteArray(0)
        val COMMAND = PtyCommand("/system/bin/sh", listOf("-sh"), mapOf("TERM" to "xterm-256color"), "/")
    }
}
