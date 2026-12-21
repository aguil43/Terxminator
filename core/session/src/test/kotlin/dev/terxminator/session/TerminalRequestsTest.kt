package dev.terxminator.session

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

class TerminalRequestsTest {
    private val requests = mutableListOf<TerminalRequest>()
    private val modes = TerminalModes { requests += it }

    private fun feed(vararg chunks: String) = chunks.forEach { modes.accept(it.toByteArray()) }
    private fun b64(text: String) = Base64.getEncoder().encodeToString(text.toByteArray())

    /** Lo que envía el proveedor osc52 de Neovim (runtime/lua/vim/ui/clipboard/osc52.lua). */
    @Test fun `Neovim copia con OSC 52`() {
        feed("\u001b]52;c;${b64("hola\nmundo ñ 🙂")}\u001b\\")
        assertEquals(listOf(TerminalRequest.WriteClipboard("c", "hola\nmundo ñ 🙂")), requests)
    }

    @Test fun `tambien terminada en BEL y troceada`() {
        val sequence = "\u001b]52;;${b64("x")}\u0007"
        sequence.forEach { feed(it.toString()) }
        assertEquals(listOf(TerminalRequest.WriteClipboard("", "x")), requests)
    }

    @Test fun `pregunta por el portapapeles`() {
        feed("\u001b]52;c;?\u001b\\")
        assertEquals(listOf(TerminalRequest.ReadClipboard("c")), requests)
    }

    /** Lo que envía Neovim para saber si puede usar OSC 52 (runtime/plugin/osc52.lua, vim.tty.query). */
    @Test fun `pregunta por capacidades`() {
        feed("\u001bP+q4D73\u001b\\")
        feed("\u001bP+q5463;524742\u001b\\")
        assertEquals(
            listOf(TerminalRequest.Capabilities(listOf("Ms")), TerminalRequest.Capabilities(listOf("Tc", "RGB"))),
            requests,
        )
    }

    @Test fun `ignora otras OSC y DCS y lo que esta mal formado`() {
        feed("\u001b]0;título de la ventana\u0007", "\u001b]8;;https://x\u001b\\", "\u001bPq#0;1;2\u001b\\")
        feed("\u001b]52;c;no es base64 *\u001b\\", "\u001bP+qZZ\u001b\\", "\u001bP+q4D7\u001b\\")
        assertEquals(emptyList<TerminalRequest>(), requests)
    }

    @Test fun `una secuencia cortada no se come lo que sigue`() {
        feed("\u001b]52;c;${b64("a")}\u001b[?1049h")
        assertEquals(emptyList<TerminalRequest>(), requests)
        assertTrue("la CSI que cortó la OSC sigue contando", modes.alternateScreen)
        feed("\u001b]52;c;${b64("a")}\u0018\u001b]52;c;${b64("b")}\u0007")
        assertEquals(listOf(TerminalRequest.WriteClipboard("c", "b")), requests)
    }

    @Test fun `una OSC enorme se descarta entera`() {
        val huge = "A".repeat(9 * 1024 * 1024)
        feed("\u001b]52;c;$huge\u0007")
        feed("\u001b]52;c;${b64("después")}\u0007")
        assertEquals(listOf(TerminalRequest.WriteClipboard("c", "después")), requests)
    }

    @Test fun `responde Ms como xterm y no conoce el resto`() {
        assertEquals("\u001bP1+r4D73=1B5D35323B25703125733B25703225730" + "7\u001b\\", String(capabilityReply("Ms")))
        assertEquals("\u001bP0+r5463\u001b\\", String(capabilityReply("Tc")))
    }

    @Test fun `contesta la lectura del portapapeles`() {
        assertEquals("\u001b]52;c;${b64("hola")}\u001b\\", String(clipboardReply("c", "hola")))
        assertEquals("sin permiso: vacío", "\u001b]52;c;\u001b\\", String(clipboardReply("c", null)))
    }
}
