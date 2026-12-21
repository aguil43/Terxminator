package dev.terxminator.pty

import dev.terxminator.session.local.PtyCommand
import dev.terxminator.session.local.PtyProcess
import dev.terxminator.ssh.TermSize
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.Timeout
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** Con procesos de verdad de este equipo, sobre el mismo pty.c que lleva la app. */
class NativePtyTest {
    @get:Rule val timeout: Timeout = Timeout(30, TimeUnit.SECONDS)

    private val opened = mutableListOf<PtyProcess>()

    @After
    fun tearDown() = opened.forEach { it.close() }

    private fun sh(script: String, size: TermSize = TermSize(80, 24), directory: String = "/"): PtyProcess =
        start(listOf("sh", "-c", script), size, directory)

    private fun start(argv: List<String>, size: TermSize = TermSize(80, 24), directory: String = "/") =
        NativePty.start(
            PtyCommand("/bin/sh", argv, mapOf("PATH" to "/usr/bin:/bin", "TERM" to "xterm-256color", "PS1" to "> "), directory),
            size,
        ).also { opened += it }

    private fun PtyProcess.readAll(): String {
        val all = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(4096)
        while (true) {
            val count = read(buffer)
            if (count < 0) return all.toString("UTF-8")
            all.write(buffer, 0, count)
        }
    }

    private fun PtyProcess.readUntil(text: String): String {
        val all = StringBuilder()
        val buffer = ByteArray(4096)
        while (text !in all) {
            val count = read(buffer)
            if (count < 0) fail("Terminó sin escribir «$text»: $all")
            all.append(String(buffer, 0, count, Charsets.UTF_8))
        }
        return all.toString()
    }

    private fun PtyProcess.type(text: String) = write(text.toByteArray())

    private fun alive(pid: String) = File("/proc/$pid").exists()

    private fun awaitDeath(pid: String) {
        while (alive(pid)) Thread.sleep(20)
    }

    @Test
    fun givesARealTerminalWithItsSizeTermAndDirectory() {
        val output = sh("test -t 0 && test -t 1 && echo tty; stty size; echo \$TERM; pwd", TermSize(120, 40), "/usr").readAll()
        assertEquals(listOf("tty", "40 120", "xterm-256color", "/usr"), output.trim().lines().map { it.trim() })
    }

    @Test
    fun announcesResizesWithSigwinch() {
        val process = sh("trap 'stty size; exit' WINCH; echo listo; while :; do sleep 0.05; done")
        process.readUntil("listo")
        process.resize(TermSize(91, 33))
        process.readUntil("33 91")
    }

    @Test
    fun reportsTheExitStatusAndTheSignal() {
        assertEquals(3, sh("exit 3").run { readAll(); waitFor() })
        assertEquals(128 + 15, sh("kill -TERM $$").run { readAll(); waitFor() })
    }

    @Test
    fun ctrlCInterruptsTheProgramButNotTheShell() {
        val process = start(listOf("sh", "-i"))
        process.type("echo ini''cio; sleep 60\r")
        process.readUntil("inicio")
        Thread.sleep(200) // que sleep esté en primer plano
        process.type("\u0003")
        process.type("echo sig''ue\r")
        process.readUntil("sigue")
    }

    @Test
    fun ctrlCWorksAlthoughTheAppIgnoresAndBlocksSignals() {
        val process = sh("grep -E 'SigBlk|SigIgn' /proc/self/status")
        val masks = process.readAll().trim().lines().map { it.substringAfter(':').trim().toULong(16) }
        assertEquals(listOf(0UL, 0UL), masks)
    }

    @Test
    fun keepsUtf8AndErasesWholeCharacters() {
        val process = sh("IFS= read -r line; printf '%s' \"\$line\" | od -An -tx1")
        Thread.sleep(200)
        process.type("añé\u007f\r")
        process.readUntil("61 c3 b1\r\n")
    }

    @Test
    fun deliversLargeOutputCompletely() {
        val output = sh("seq 1 200000; echo fin").readAll().replace("\r", "").lines()
        assertEquals("200000", output[199_999])
        assertEquals("fin", output[200_000])
    }

    @Test
    fun writesMoreThanTheTerminalHoldsWhileTheProgramReads() {
        val process = sh("stty raw -echo; echo listo; head -c 300000 | wc -c")
        process.readUntil("listo")
        process.write(ByteArray(300_000) { 'x'.code.toByte() })
        process.readUntil("300000")
    }

    @Test
    fun theShellReceivesNoDescriptorsOfTheApp() {
        File("/etc/passwd").inputStream().use {
            // 3 es el del propio listado.
            val fds = sh("exec ls /proc/self/fd").readAll().split(Regex("\\s+")).filter { it.isNotEmpty() }
            assertEquals(listOf("0", "1", "2", "3"), fds)
        }
    }

    @Test
    fun failsWithTheReasonIfItCannotStart() {
        fun reasonOf(command: PtyCommand) = try {
            opened += NativePty.start(command, TermSize(80, 24))
            null
        } catch (e: IOException) {
            e.message
        }
        assertTrue(reasonOf(PtyCommand("/no/existe", listOf("x"), emptyMap(), "/"))!!.contains("No such file"))
        assertTrue(reasonOf(PtyCommand("/etc/passwd", listOf("x"), emptyMap(), "/"))!!.contains("Permission denied"))
        assertTrue(reasonOf(PtyCommand("/bin/sh", listOf("sh"), emptyMap(), "/no/existe"))!!.contains("No such file"))
    }

    @Test
    fun endsWithTheShellEvenIfABackgroundProcessKeepsTheTerminal() {
        val process = sh("trap '' HUP; sleep 60 & echo pid=$!=; exit 5")
        val pid = process.readAll().substringAfter("pid=").substringBefore('=')
        assertEquals(5, process.waitFor())
        process.close()
        awaitDeath(pid)
    }

    @Test
    fun endsWithTheShellEvenIfABackgroundProcessNeverStopsWriting() {
        val process = sh("trap '' HUP; yes & exit 0")
        process.readAll()
        assertEquals(0, process.waitFor())
    }

    /** Como el :terminal de Neovim: un nieto en su propia sesión (setsid), que además ignora SIGHUP. */
    @Test
    fun closingAlsoEndsDescendantsInAnotherSession() {
        val script = File.createTempFile("nieto", ".sh").apply {
            deleteOnExit()
            writeText("setsid sh -c 'trap \"\" HUP TERM; exec sleep 60' &\necho nieto=\$!=\nwait\n")
        }
        val process = sh("sh ${script.path}; while :; do sleep 1; done")
        val grandchild = process.readUntil("=\r\n").substringAfter("nieto=").substringBefore('=')
        assertTrue(alive(grandchild))
        process.close()
        awaitDeath(grandchild)
    }

    @Test
    fun closingUnblocksReadsAndWritesAndLeavesNoProcesses() {
        val process = sh("trap '' HUP TERM; stty raw -echo; setsid sleep 0; nohup sleep 60 >/dev/null & echo pid=$!=$$=; while :; do sleep 1; done")
        val (child, shell) = process.readUntil("=\n").substringAfter("pid=").split('=')
        assertTrue(alive(child) && alive(shell))
        val reader = thread { process.readAll() }
        val writer = thread { process.write(ByteArray(1_000_000)) } // nadie lo lee: se atasca
        Thread.sleep(200)
        assertTrue(reader.isAlive && writer.isAlive)

        process.close()
        process.close()
        reader.join()
        writer.join()
        awaitDeath(child)
        awaitDeath(shell)
        assertEquals(-1, process.read(ByteArray(10)))
        process.type("x")
        process.resize(TermSize(10, 10))
    }

    @Test
    fun openingAndClosingManyLeaksNoDescriptors() {
        fun openFds() = File("/proc/self/fd").list()!!.size
        sh("exit").run { readAll(); close() }
        val before = openFds()
        repeat(50) { sh("exit").run { readAll(); close() } }
        assertFalse("${openFds()} descriptores, antes $before", openFds() > before + 5)
    }
}
