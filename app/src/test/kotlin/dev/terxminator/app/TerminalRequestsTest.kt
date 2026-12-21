package dev.terxminator.app

import android.content.ClipData
import android.content.ClipboardManager
import android.os.Looper
import dev.terxminator.session.TerminalRequest
import dev.terxminator.session.capabilityReply
import dev.terxminator.session.clipboardReply
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [31])
class TerminalRequestsTest {
    private val context = RuntimeEnvironment.getApplication()
    private val clipboard = context.getSystemService(ClipboardManager::class.java)
    private val requests = TerminalRequests(context) { emptyList() }
    private val replies = mutableListOf<ByteArray>()

    private fun handle(request: TerminalRequest, local: Boolean = true) {
        requests.handle(request, canRead = { local }, respond = { replies += it })
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test fun `copiar desde Neovim llega al portapapeles de Android`() {
        handle(TerminalRequest.WriteClipboard("c", "hola\nmundo"), local = false)
        assertEquals("hola\nmundo", clipboard.primaryClip!!.getItemAt(0).text)
        assertTrue(replies.isEmpty())
    }

    @Test fun `una sesion local puede leerlo`() {
        clipboard.setPrimaryClip(ClipData.newPlainText("x", "pegado"))
        handle(TerminalRequest.ReadClipboard("c"))
        assertArrayEquals(clipboardReply("c", "pegado"), replies.single())
    }

    @Test fun `una sesion SSH recibe una respuesta vacia`() {
        clipboard.setPrimaryClip(ClipData.newPlainText("x", "contraseña"))
        handle(TerminalRequest.ReadClipboard("c"), local = false)
        assertArrayEquals(clipboardReply("c", null), replies.single())
    }

    @Test fun `contesta todas las capacidades de una vez`() {
        handle(TerminalRequest.Capabilities(listOf("Ms", "Tc")))
        assertArrayEquals(capabilityReply("Ms") + capabilityReply("Tc"), replies.single())
    }
}
