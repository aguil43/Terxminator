package dev.terxminator.aurx

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.rules.Timeout
import java.io.File
import java.net.StandardProtocolFamily
import java.net.SocketAddress
import java.nio.channels.Channels
import java.nio.channels.ServerSocketChannel
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** El aurx.c de la app, compilado para este equipo, contra [serveAurx] en un socket de verdad. */
class ClientTest {
    @get:Rule val timeout: Timeout = Timeout(30, TimeUnit.SECONDS)
    @get:Rule val folder = TemporaryFolder()

    private val opened = mutableListOf<AutoCloseable>()

    @After
    fun tearDown() = opened.forEach { it.close() }

    /** Por reflexión: el android.jar con el que se compila no tiene los sockets Unix del JDK. */
    private fun bind(): ServerSocketChannel {
        val family = Class.forName("java.net.ProtocolFamily")
        val unix = StandardProtocolFamily::class.java.enumConstants!!.first { it.toString() == "UNIX" }
        val server = ServerSocketChannel::class.java.getMethod("open", family).invoke(null, unix) as ServerSocketChannel
        val address = Class.forName("java.net.UnixDomainSocketAddress").getMethod("of", String::class.java)
            .invoke(null, File(folder.root, "aurx.sock").path)
        ServerSocketChannel::class.java.getMethod("bind", SocketAddress::class.java).invoke(server, address)
        opened += server
        return server
    }

    private fun listen(handler: (Request, AurxIo) -> Int) {
        val server = bind()
        thread(isDaemon = true) {
            server.accept().use {
                serveAurx(Channels.newInputStream(it), Channels.newOutputStream(it), closeInput = { it.shutdownInput() }, handler = handler)
            }
        }
    }

    private fun client(vararg args: String, directory: String? = folder.root.path): Process {
        val builder = ProcessBuilder(System.getProperty("aurx.client"), *args).directory(folder.root)
        builder.environment().remove("AURX_DIR")
        if (directory != null) builder.environment()["AURX_DIR"] = directory
        return builder.start().also { process -> opened += AutoCloseable { process.destroyForcibly() } }
    }

    private class Result(val code: Int, val out: String, val err: String)

    private fun Process.result(input: String = ""): Result {
        outputStream.use { it.write(input.toByteArray()) }
        val out = inputStream.readBytes().decodeToString()
        val err = errorStream.readBytes().decodeToString()
        return Result(waitFor(), out, err)
    }

    @Test
    fun sendsItsArgumentsAndShowsOutputAndCode() {
        var seen: Request? = null
        val long = "y".repeat(200_000)
        listen { request, io ->
            seen = request
            io.out(long)
            io.err("aviso")
            4
        }
        val result = client("search", "con espacios", "ñ", "").result()
        assertEquals(4, result.code)
        assertEquals("$long\n", result.out)
        assertEquals("aviso\n", result.err)
        assertEquals(listOf("search", "con espacios", "ñ", ""), seen!!.args)
        assertEquals(folder.root.canonicalPath, seen!!.directory)
        assertEquals(false, seen!!.terminal)
    }

    @Test
    fun answersQuestionsLineByLine() {
        listen { _, io ->
            io.out(io.ask("uno? ") + "|" + io.ask("dos? ") + "|" + io.ask("tres? "))
            0
        }
        val result = client().result("sí\nno")
        assertEquals("sí|no|\n", result.out)
        assertEquals("uno? dos? tres? ", result.err)
    }

    @Test
    fun killingTheClientCancelsTheWork() {
        val cancelled = CountDownLatch(1)
        listen { _, io ->
            io.out("trabajando")
            try {
                while (true) {
                    io.checkCancelled()
                    Thread.sleep(10)
                }
            } catch (e: AurxCancelled) {
                cancelled.countDown()
                throw e
            }
            @Suppress("UNREACHABLE_CODE") 0
        }
        val process = client()
        assertEquals("trabajando", process.inputStream.bufferedReader().readLine())
        process.destroy()
        assertTrue(cancelled.await(10, TimeUnit.SECONDS))
    }

    @Test
    fun saysSoWhenTheAppDoesNotAnswer() {
        val result = client("search").result() // nadie escucha
        assertEquals(1, result.code)
        assertTrue(result.err, "Terxminator no responde" in result.err)
    }

    @Test
    fun saysSoWhenTheConnectionEndsWithoutACode() {
        val server = bind()
        thread(isDaemon = true) { server.accept().close() }
        val result = client("search").result()
        assertEquals(1, result.code)
        assertTrue(result.err, "Terxminator no responde" in result.err)
    }

    @Test
    fun needsADirectoryThatFitsInTheSocketAddress() {
        assertTrue("falta AURX_DIR" in client(directory = null).result().err)
        val result = client(directory = "/tmp/" + "d".repeat(200)).result()
        assertEquals(1, result.code)
        assertTrue("no responde" in result.err)
    }
}
