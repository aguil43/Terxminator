package dev.terxminator.session.local

import dev.terxminator.ssh.TermSize
import java.io.IOException

/** Qué ejecutar. [argv] incluye el nombre del programa; si empieza por `-`, la shell es de inicio de sesión. */
data class PtyCommand(
    val path: String,
    val argv: List<String>,
    val env: Map<String, String>,
    val directory: String,
)

fun interface PtyLauncher {
    /** @throws IOException si no se pudo ejecutar */
    fun start(command: PtyCommand, size: TermSize): PtyProcess
}

/** Un proceso con su terminal. Las llamadas bloquean el hilo, salvo [close] y [resize]. */
interface PtyProcess {
    /** Bytes leídos, o -1 al terminar el proceso o tras [close]. */
    fun read(buffer: ByteArray): Int

    /** Si el proceso ya terminó, descarta los datos. */
    fun write(data: ByteArray)
    fun resize(size: TermSize)

    /** Código de salida; 128 + señal si lo mató una. */
    fun waitFor(): Int

    /** Termina el proceso y lo que haya lanzado, y desbloquea las llamadas en espera. Se puede repetir. */
    fun close()
}
