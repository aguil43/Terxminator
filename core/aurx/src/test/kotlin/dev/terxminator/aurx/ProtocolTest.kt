package dev.terxminator.aurx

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
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.InputStream
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [31])
class ProtocolTest {
    @get:Rule val folder = TemporaryFolder()
    @get:Rule val timeout: Timeout = Timeout(30, TimeUnit.SECONDS)

    private fun replies(bytes: ByteArray): List<Pair<Char, String>> {
        val input = DataInputStream(bytes.inputStream())
        return generateSequence {
            val type = input.read()
            if (type < 0) null else type.toChar() to String(ByteArray(input.readInt()).also { input.readFully(it) })
        }.toList()
    }

    /** Con todo lo que envía el cliente ya escrito y la conexión abierta. */
    private fun serve(sent: ByteArray, handler: (Request, AurxIo) -> Int): List<Pair<Char, String>> {
        val client = PipedOutputStream()
        val input = PipedInputStream(client, 1 shl 20)
        client.write(sent)
        val output = ByteArrayOutputStream()
        serveAurx(input, output, closeInput = { client.close() }, handler = handler)
        return replies(output.toByteArray())
    }

    private val invalid = listOf('E' to "aurx: petición no válida\n", 'X' to "\u0001")

    @Test
    fun passesTheRequestAndSendsOutputAndCode() {
        var seen: Request? = null
        val replies = serve(request("inspect", "año")) { request, io ->
            seen = request
            io.out("uno")
            io.err("dos")
            3
        }
        assertEquals("/casa", seen!!.directory)
        assertTrue(seen!!.terminal)
        assertEquals(listOf("inspect", "año"), seen!!.args)
        assertEquals(listOf('O' to "uno\n", 'E' to "dos\n", 'X' to "\u0003"), replies)
    }

    @Test
    fun splitsLongOutput() {
        val replies = serve(request()) { _, io -> io.out("x".repeat(MAX_FRAME * 2)); 0 }
        assertEquals(listOf(MAX_FRAME, MAX_FRAME, 1), replies.filter { it.first == 'O' }.map { it.second.length })
    }

    private fun assertRejected(sent: ByteArray) {
        var called = false
        val output = ByteArrayOutputStream()
        serveAurx(sent.inputStream(), output, closeInput = {}) { _, _ -> called = true; 0 }
        assertFalse(called)
        assertEquals(invalid, replies(output.toByteArray()))
    }

    @Test
    fun rejectsATruncatedOrForeignRequest() {
        val good = request("search")
        for (size in listOf(0, 3, PREFACE.length, good.size - 1, good.size - 7)) assertRejected(good.copyOf(size))
        assertRejected("GET / HTTP/1.1\r\n\r\n".toByteArray())
        assertRejected(PREFACE.toByteArray() + frames('G' to "")) // sin carpeta ni terminal
        assertRejected(PREFACE.toByteArray() + frames('D' to "/", 'D' to "/"))
        assertRejected(PREFACE.toByteArray() + frames('Z' to ""))
    }

    @Test
    fun rejectsAHugeFrameAndTooManyArguments() {
        val huge = byteArrayOf('A'.code.toByte(), 0x7f, -1, -1, -1)
        assertRejected(PREFACE.toByteArray() + huge)
        assertRejected(PREFACE.toByteArray() + byteArrayOf('A'.code.toByte(), -1, -1, -1, -1))
        assertRejected(request(*Array(65) { "a" }))
        assertRejected(request("x".repeat(40_000), "x".repeat(40_000)))
    }

    @Test
    fun asksAndGetsTheAnswer() {
        val client = PipedOutputStream()
        val input = PipedInputStream(client)
        val replied = PipedInputStream()
        val output = PipedOutputStream(replied)
        client.write(request())
        var answer = ""
        val server = thread {
            serveAurx(input, output, closeInput = { client.close() }) { _, io -> answer = io.ask("¿Seguir? "); 0 }
            output.close()
        }
        val source = DataInputStream(replied)
        assertEquals('Q', source.read().toChar())
        assertEquals("¿Seguir? ", String(ByteArray(source.readInt()).also { source.readFully(it) }))
        client.write(frames('R' to "s"))
        client.flush()
        server.join()
        assertEquals("s", answer)
    }

    @Test
    fun knowsWhetherSomeoneCanAnswer() {
        var interactive = false
        serve(request()) { _, io -> interactive = io.interactive; 0 }
        assertTrue(interactive)
        serve(PREFACE.toByteArray() + frames('D' to "/", 'T' to "0", 'G' to "")) { _, io -> interactive = io.interactive; 0 }
        assertFalse(interactive)
    }

    @Test
    fun cancellingAtTheInstallQuestionChangesNothing() {
        val tablet = Tablet(folder.newFolder())
        tablet.publish(files = mapOf("a" to "1"))
        tablet.write("a", "mío")
        val before = tablet.snapshot()
        val cli = tablet.engine().first
        val client = PipedOutputStream()
        val input = PipedInputStream(client)
        val replied = PipedInputStream(1 shl 16)
        val output = PipedOutputStream(replied)
        client.write(request("install", "demo"))
        val server = thread {
            serveAurx(input, output, closeInput = {}) { request, io -> cli.run(request.args, tablet.root, io) }
        }
        val source = DataInputStream(replied)
        do {
            val type = source.read().toChar()
            source.readFully(ByteArray(source.readInt()))
        } while (type != 'Q')
        client.close() // Ctrl+C
        server.join()
        assertEquals(before, tablet.snapshot())
        tablet.assertSettled()
        assertEquals("No hay ningún paquete instalado.\n", tablet.run("list", cli = cli).out)
    }

    /** El cliente se va (o envía algo que no toca) mientras se trabaja sin escribir nada. */
    private fun assertCancels(end: (PipedOutputStream) -> Unit) {
        val client = PipedOutputStream()
        val input: InputStream = PipedInputStream(client)
        client.write(request())
        val working = CountDownLatch(1)
        val output = ByteArrayOutputStream()
        var cancelled = false
        val server = thread {
            serveAurx(input, output, closeInput = {}) { _, io ->
                working.countDown()
                try {
                    while (true) {
                        io.checkCancelled()
                        Thread.sleep(10)
                    }
                } catch (e: AurxCancelled) {
                    cancelled = true
                    throw e
                }
                @Suppress("UNREACHABLE_CODE") 0
            }
        }
        working.await()
        end(client)
        server.join()
        assertTrue(cancelled)
        assertEquals(0, output.size())
    }

    @Test
    fun closingTheConnectionCancelsTheWork() = assertCancels { it.close() }

    @Test
    fun anUnexpectedFrameCancelsTheWork() = assertCancels {
        it.write(frames('R' to "nadie preguntó"))
        it.close()
    }

    @Test
    fun whatIsRegisteredIsClosedOnCancel() {
        val closed = mutableListOf<String>()
        val client = PipedOutputStream()
        val input = PipedInputStream(client)
        client.write(request())
        val cancelled = CountDownLatch(1)
        serveAurx(input, ByteArrayOutputStream(), closeInput = {}) { _, io ->
            io.onCancel { closed += "retirado" }.close()
            io.onCancel { closed += "pendiente"; cancelled.countDown() }
            client.close()
            cancelled.await()
            io.onCancel { closed += "tarde" } // ya cancelado: al momento
            0
        }
        assertEquals(listOf("pendiente", "tarde"), closed)
    }

    @Test
    fun theStatusLineRewritesItself() {
        val replies = serve(request()) { _, io -> io.status("50 %"); io.status(""); 0 }
        assertEquals(listOf('E' to "\r\u001b[K50 %", 'E' to "\r\u001b[K", 'X' to "\u0000"), replies)
    }

    @Test
    fun aFailureIsReportedAndDoesNotPropagate() {
        val failures = mutableListOf<Throwable>()
        val output = ByteArrayOutputStream()
        val client = PipedOutputStream()
        val input = PipedInputStream(client)
        client.write(request())
        serveAurx(input, output, closeInput = { client.close() }, report = { failures += it }) { _, _ -> error("roto") }
        assertEquals(listOf('E' to "aurx: error interno\n", 'X' to "\u0001"), replies(output.toByteArray()))
        assertEquals("roto", failures.single().message)
    }
}
