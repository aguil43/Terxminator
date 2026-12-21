package dev.terxminator.app

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Handler
import android.os.Looper
import dev.terxminator.session.TerminalRequest
import dev.terxminator.session.TerminalSession
import dev.terxminator.session.capabilityReply
import dev.terxminator.session.clipboardReply
import dev.terxminator.session.local.LocalTransport

/**
 * Atiende lo que los programas piden al terminal y termlib no hace (ver [TerminalRequest]): el
 * portapapeles de Neovim ("+y, "+p) y la pregunta con la que descubre que puede usarlo.
 *
 * Copiar se permite a cualquier sesión, como en los terminales de escritorio. Leer el portapapeles, solo a
 * las locales: un servidor SSH podría leer en silencio lo que se haya copiado (contraseñas incluidas). A las
 * demás se les contesta vacío, para que el programa no se quede esperando.
 */
class TerminalRequests(private val context: Context, private val sessions: () -> List<TerminalSession>) {
    private val main = Handler(Looper.getMainLooper())
    private val clipboard by lazy { context.getSystemService(ClipboardManager::class.java) }

    /** Desde el hilo que lee la salida de la sesión. */
    fun handle(backend: TermlibBackend, request: TerminalRequest) =
        handle(request, canRead = { isLocal(backend) }, respond = backend::respond)

    /** [canRead] se consulta en el hilo principal; [respond] puede llamarse desde cualquiera. */
    internal fun handle(request: TerminalRequest, canRead: () -> Boolean, respond: (ByteArray) -> Unit) {
        when (request) {
            is TerminalRequest.Capabilities -> respond(request.names.map(::capabilityReply).reduce(ByteArray::plus))
            is TerminalRequest.WriteClipboard -> main.post {
                clipboard.setPrimaryClip(ClipData.newPlainText("Terminal", request.text))
            }
            is TerminalRequest.ReadClipboard -> main.post {
                respond(clipboardReply(request.selection, if (canRead()) readClipboard() else null))
            }
        }
    }

    private fun isLocal(backend: TermlibBackend) =
        sessions().firstOrNull { it.backend === backend }?.transport is LocalTransport

    private fun readClipboard(): String? =
        clipboard.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString()
}
