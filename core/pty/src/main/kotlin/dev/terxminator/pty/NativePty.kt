package dev.terxminator.pty

import dev.terxminator.session.local.PtyCommand
import dev.terxminator.session.local.PtyLauncher
import dev.terxminator.session.local.PtyProcess
import dev.terxminator.ssh.TermSize
import java.io.File
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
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
    private var remainingAfterExit = MAX_OUTPUT_AFTER_EXIT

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
        if (released || closing || remainingAfterExit <= 0) return -1
        val count = PtyCalls.read(master, wake, buffer)
        if (count < 0) return -1
        if (exited.count == 0L) remainingAfterExit -= count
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
        }
    }

    /** Solo mientras no se haya recogido: después, el pid podría ser de otro. */
    private fun signalShell(number: Int) = synchronized(reaping) {
        if (exited.count > 0) PtyCalls.signal(-pid, number)
    }

    /** Procesos que siguen en la sesión de esta shell; su identificador es el pid con el que nació. */
    private fun survivors(): List<Int> = File("/proc").list().orEmpty().mapNotNull { it.toIntOrNull() }.filter {
        val stat = try {
            File("/proc/$it/stat").readText()
        } catch (_: IOException) {
            return@filter false // terminó, o es de otra app
        }
        // «pid (nombre) estado ppid pgrp session …»; el nombre puede llevar espacios y paréntesis.
        stat.substringAfterLast(')').trim().split(' ').getOrNull(3) == pid.toString()
    }

    private companion object {
        const val SIGHUP = 1
        const val SIGKILL = 9
        const val GRACE_MS = 2_000L
        const val MAX_OUTPUT_AFTER_EXIT = 256 * 1024
    }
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
