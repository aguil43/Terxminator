package dev.terxminator.pty

import dev.terxminator.session.local.PtyCommand
import dev.terxminator.session.local.PtyLauncher
import dev.terxminator.session.local.PtyProcess
import dev.terxminator.ssh.TermSize
import java.io.File
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.locks.ReentrantReadWriteLock
import kotlin.concurrent.read
import kotlin.concurrent.thread
import kotlin.concurrent.write

/** Procesos de este equipo con un terminal de verdad. */
object NativePty : PtyLauncher {
    override fun start(command: PtyCommand, size: TermSize): PtyProcess {
        val result = IntArray(3)
        val error = PtyCalls.start(
            path = command.path.toByteArray(),
            argv = command.argv.map { it.toByteArray() }.toTypedArray(),
            env = command.env.map { (name, value) -> "$name=$value".toByteArray() }.toTypedArray(),
            cwd = command.directory.toByteArray(),
            cols = size.cols,
            rows = size.rows,
            result = result,
        )
        if (error != 0) throw IOException("No se pudo abrir ${command.path}: ${PtyCalls.describe(error)}")
        return NativePtyProcess(pid = result[0], master = result[1], wake = result[2])
    }
}

private class NativePtyProcess(private val pid: Int, private val master: Int, private val wake: Int) : PtyProcess {
    /** Lectura: usar los descriptores. Escritura: cerrarlos, cuando ya nadie los usa. */
    private val descriptors = ReentrantReadWriteLock()
    private var released = false
    @Volatile private var closing = false

    private val exited = CountDownLatch(1)
    @Volatile private var exitStatus = -1
    private val reaping = Any()

    /** Lo que aún se entrega tras terminar la shell: otro proceso podría seguir escribiendo sin fin. */
    private val remainingAfterExit = AtomicInteger(MAX_OUTPUT_AFTER_EXIT)

    init {
        // Manda el fin del proceso, no el del terminal, que un programa en segundo plano mantiene abierto.
        thread(name = "pty-$pid", isDaemon = true) {
            PtyCalls.awaitExit(pid)
            synchronized(reaping) {
                exitStatus = PtyCalls.reap(pid)
                exited.countDown()
            }
            descriptors.read { if (!released) PtyCalls.wake(wake) }
        }
    }

    override fun read(buffer: ByteArray): Int = descriptors.read {
        if (released || closing || remainingAfterExit.get() <= 0) return -1
        val count = PtyCalls.read(master, wake, buffer)
        if (count < 0) return -1
        if (exited.count == 0L) remainingAfterExit.addAndGet(-count)
        count
    }

    override fun write(data: ByteArray) = descriptors.read {
        if (!released && !closing) PtyCalls.write(master, wake, data)
    }

    override fun resize(size: TermSize) = descriptors.read {
        if (!released) PtyCalls.resize(master, size.cols, size.rows)
    }

    override fun waitFor(): Int {
        exited.await()
        return exitStatus
    }

    override fun close() {
        synchronized(this) {
            if (closing) return
            closing = true
        }
        descriptors.read { PtyCalls.wake(wake) } // suelta las lecturas y escrituras en espera
        // Antes de que muera la shell: después, sus descendientes pasan a init y ya no se sabe de quién eran.
        // Los de otra sesión (el :terminal de Neovim usa setsid) no reciben el SIGHUP del terminal.
        // Solo si la shell no se ha recogido: después, su pid podría ser de otro.
        val tree = synchronized(reaping) { if (exited.count > 0) descendants(pid, Proc.snapshot()) else emptyList() }
        tree.forEach { it.signal(SIGHUP) }
        signalShell(SIGHUP)
        descriptors.write {
            released = true
            PtyCalls.close(master) // el kernel envía además SIGHUP al programa en primer plano
            PtyCalls.close(wake)
        }
        thread(name = "pty-$pid-fin", isDaemon = true) {
            exited.await(GRACE_MS, TimeUnit.MILLISECONDS)
            signalShell(SIGKILL)
            // Sin ventana no hay forma de verlos ni de pararlos: gastarían batería sin que se note.
            survivors().forEach { PtyCalls.signal(it, SIGKILL) }
            tree.forEach { it.signal(SIGKILL) }
        }
    }

    /** Solo mientras no se haya recogido: después, el pid podría ser de otro. */
    private fun signalShell(number: Int) = synchronized(reaping) {
        if (exited.count > 0) PtyCalls.signal(-pid, number)
    }

    /** Procesos que siguen en la sesión de esta shell; su identificador es el pid con el que nació. */
    private fun survivors(): List<Int> = Proc.snapshot().filter { it.session == pid }.map { it.pid }

    private companion object {
        const val SIGHUP = 1
        const val SIGKILL = 9
        const val GRACE_MS = 2_000L
        const val MAX_OUTPUT_AFTER_EXIT = 256 * 1024
    }
}

/** Un proceso según /proc/<pid>/stat. [start] (en ticks desde el arranque) distingue un pid reutilizado. */
internal data class Proc(val pid: Int, val ppid: Int, val session: Int, val start: Long) {
    /** Solo si sigue siendo el mismo proceso. */
    fun signal(number: Int) {
        if (read(pid)?.start == start) PtyCalls.signal(pid, number)
    }

    companion object {
        /** Los procesos que esta app puede ver: los suyos. */
        fun snapshot(): List<Proc> = File("/proc").list().orEmpty().mapNotNull { it.toIntOrNull()?.let(::read) }

        fun read(pid: Int): Proc? = try {
            parse(pid, File("/proc/$pid/stat").readText())
        } catch (_: IOException) {
            null // terminó, o es de otra app
        }

        /** «pid (nombre) estado ppid pgrp session … starttime(22) …»; el nombre puede llevar espacios y paréntesis. */
        fun parse(pid: Int, stat: String): Proc? {
            val fields = stat.substringAfterLast(')').trim().split(' ')
            return Proc(
                pid = pid,
                ppid = fields.getOrNull(1)?.toIntOrNull() ?: return null,
                session = fields.getOrNull(3)?.toIntOrNull() ?: return null,
                start = fields.getOrNull(19)?.toLongOrNull() ?: return null,
            )
        }
    }
}

/** Hijos, nietos… de [root] (sin él), según [procs]. */
internal fun descendants(root: Int, procs: List<Proc>): List<Proc> {
    val children = procs.groupBy { it.ppid }
    val found = mutableListOf<Proc>()
    val pending = ArrayDeque(listOf(root))
    while (pending.isNotEmpty()) {
        children[pending.removeFirst()].orEmpty().forEach {
            if (it.pid != root && found.none { f -> f.pid == it.pid }) {
                found += it
                pending += it.pid
            }
        }
    }
    return found
}

/** Funciones de pty.c. */
internal object PtyCalls {
    init { System.loadLibrary("terxpty") }

    /** 0, con [result] = {pid, master, wake}; o el errno del fallo. */
    @JvmStatic external fun start(
        path: ByteArray,
        argv: Array<ByteArray>,
        env: Array<ByteArray>,
        cwd: ByteArray,
        cols: Int,
        rows: Int,
        result: IntArray,
    ): Int

    /** Bytes leídos, o negativo si no hay más. */
    @JvmStatic external fun read(master: Int, wake: Int, buffer: ByteArray): Int
    @JvmStatic external fun write(master: Int, wake: Int, bytes: ByteArray)
    @JvmStatic external fun resize(master: Int, cols: Int, rows: Int)
    @JvmStatic external fun awaitExit(pid: Int)
    @JvmStatic external fun reap(pid: Int): Int
    @JvmStatic external fun signal(pid: Int, number: Int)
    @JvmStatic external fun wake(wake: Int)
    @JvmStatic external fun close(fd: Int)
    @JvmStatic external fun describe(error: Int): String
}
