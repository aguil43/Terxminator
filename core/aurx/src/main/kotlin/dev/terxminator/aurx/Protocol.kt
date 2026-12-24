package dev.terxminator.aurx

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.LinkedBlockingQueue
import kotlin.concurrent.thread

/*
 * El protocolo entre el cliente (src/main/c/aurx.c) y la app, sobre un socket Unix.
 *
 * El cliente envía "AURX1\n" y después tramas [tipo, 1 byte][longitud, u32 big-endian][datos], de 64 KB
 * como mucho, con los textos en UTF-8:
 *   cliente → app:  D carpeta actual, T "1"/"0" (stdin y stdout son un terminal), A un argumento
 *                   (se repite), G empezar, R respuesta a una pregunta
 *   app → cliente:  O stdout, E stderr, Q pregunta, X código de salida (1 byte; la última)
 * Tras G el cliente solo envía R, y solo si se le pregunta. Cualquier otra cosa, o que cierre la conexión
 * (Ctrl+C), cancela el trabajo.
 */

internal const val PREFACE = "AURX1\n"
internal const val MAX_FRAME = 64 * 1024
private const val MAX_ARGS = 64
private const val MAX_ARGS_BYTES = 64 * 1024

class Request(val directory: String, val terminal: Boolean, val args: List<String>)

private class Frame(val type: Char, val data: ByteArray)

private fun DataInputStream.readFrame(): Frame {
    val type = readUnsignedByte().toChar()
    val size = readInt()
    if (size < 0 || size > MAX_FRAME) throw IOException("Trama demasiado grande")
    return Frame(type, ByteArray(size).also { readFully(it) })
}

private fun readRequest(input: DataInputStream): Request {
    val preface = ByteArray(PREFACE.length).also { input.readFully(it) }
    if (preface.decodeToString() != PREFACE) throw IOException("No es el protocolo de aurx")
    var directory: String? = null
    var terminal: Boolean? = null
    val args = mutableListOf<String>()
    var total = 0
    while (true) {
        val frame = input.readFrame()
        val text = frame.data.decodeToString()
        when {
            frame.type == 'D' && directory == null -> directory = text
            frame.type == 'T' && terminal == null && (text == "0" || text == "1") -> terminal = text == "1"
            frame.type == 'A' -> {
                total += frame.data.size
                if (args.size == MAX_ARGS || total > MAX_ARGS_BYTES) throw IOException("Demasiados argumentos")
                args += text
            }
            frame.type == 'G' && directory != null && terminal != null -> return Request(directory, terminal, args)
            else -> throw IOException("Trama inesperada: ${frame.type.code}")
        }
    }
}

/**
 * Atiende una petición: la lee de [input], la pasa a [handler] y envía lo que escriba y su código. Mientras
 * trabaja, otro hilo sigue leyendo para enterarse de que el cliente se ha ido; [closeInput] debe
 * desbloquear esa lectura al terminar. [started] avisa de que la petición está completa y [report] recibe
 * los fallos. Bloquea hasta acabar.
 */
fun serveAurx(
    input: InputStream,
    output: OutputStream,
    closeInput: () -> Unit,
    started: () -> Unit = {},
    report: (Throwable) -> Unit = {},
    handler: (Request, AurxIo) -> Int,
) {
    val source = DataInputStream(input)
    val connection = Connection(DataOutputStream(output))
    val request = try {
        readRequest(source).also { started() }
    } catch (e: IOException) {
        report(e)
        connection.finish("aurx: petición no válida", Exit.ERROR)
        return
    }
    connection.interactive = request.terminal
    val reader = thread(name = "aurx-entrada", isDaemon = true) { connection.listen(source) }
    try {
        val code = try {
            handler(request, connection)
        } catch (e: AurxCancelled) {
            return
        } catch (e: Throwable) { // que un fallo aquí no tumbe la app
            report(e)
            connection.finish("aurx: error interno", Exit.ERROR)
            return
        }
        connection.finish(null, code)
    } finally {
        try {
            closeInput()
        } catch (e: IOException) {
            report(e)
        }
        reader.join(1000)
    }
}

private class Connection(private val output: DataOutputStream) : AurxIo {
    private class Answer(val text: String?) // null: el cliente ya no está

    override var interactive = false

    private val answers = LinkedBlockingQueue<Answer>()

    @Volatile private var cancelled = false

    private val closers = mutableSetOf<() -> Unit>() // protege también el paso a cancelado

    @Volatile private var asking = false

    fun listen(input: DataInputStream) {
        try {
            while (true) {
                val frame = input.readFrame()
                if (frame.type != 'R' || !asking) break
                asking = false
                answers.put(Answer(frame.data.decodeToString()))
            }
        } catch (_: IOException) {
            // conexión cerrada
        }
        cancel()
        answers.put(Answer(null))
    }

    private fun cancel() {
        val pending = synchronized(closers) {
            cancelled = true
            closers.toList().also { closers.clear() }
        }
        pending.forEach { it() }
    }

    override fun onCancel(close: () -> Unit): AutoCloseable {
        synchronized(closers) {
            if (!cancelled) {
                closers += close
                return AutoCloseable { synchronized(closers) { closers -= close } }
            }
        }
        close()
        return AutoCloseable {}
    }

    override fun status(text: String) = send('E', "\r\u001b[K$text")

    override fun out(text: String) = send('O', "$text\n")

    override fun err(text: String) = send('E', "$text\n")

    override fun ask(question: String): String {
        require(question.toByteArray().size <= MAX_FRAME) // partida, serían varias preguntas
        checkCancelled()
        asking = true
        send('Q', question)
        return answers.take().text ?: throw AurxCancelled()
    }

    override fun checkCancelled() {
        if (cancelled) throw AurxCancelled()
    }

    /** El cierre: un último mensaje, si lo hay, y el código. Si ya no hay nadie, da igual. */
    fun finish(message: String?, code: Int) {
        try {
            if (message != null) frames('E', "$message\n".toByteArray())
            frames('X', byteArrayOf(code.toByte()))
        } catch (_: IOException) {
            // el cliente se ha ido
        }
    }

    private fun send(type: Char, text: String) {
        checkCancelled()
        try {
            frames(type, text.toByteArray())
        } catch (_: IOException) {
            cancel()
            throw AurxCancelled()
        }
    }

    @Synchronized
    private fun frames(type: Char, data: ByteArray) {
        var from = 0
        do {
            val size = minOf(MAX_FRAME, data.size - from)
            output.writeByte(type.code)
            output.writeInt(size)
            output.write(data, from, size)
            from += size
        } while (from < data.size)
        output.flush()
    }
}
