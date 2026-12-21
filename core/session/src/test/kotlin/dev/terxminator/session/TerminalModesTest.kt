package dev.terxminator.session

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TerminalModesTest {
    private val modes = TerminalModes()

    private fun feed(vararg chunks: String) = chunks.forEach { modes.accept(it.toByteArray()) }

    /** Lo que envía Claude Code 2.1 al arrancar, capturado de una ejecución real. */
    @Test fun `Claude Code activa pantalla alterna y raton SGR`() {
        feed("\u001b[?25h\u001b[?2004h\u001b[?2031h\u001b[?1004h\u001b[?1049h\u001b[?1000h\u001b[?1002h\u001b[?1003h\u001b[?1006h")
        assertTrue(modes.alternateScreen)
        assertTrue(modes.mouseTracking)
        assertEquals(MouseEncoding.SGR, modes.mouseEncoding)
    }

    @Test fun `al salir lo desactiva todo`() {
        feed("\u001b[?1049h\u001b[?1000;1002;1006h")
        feed("\u001b[?1006l\u001b[?1002l\u001b[?1000l\u001b[?1049l")
        assertFalse(modes.alternateScreen)
        assertFalse(modes.mouseTracking)
        assertEquals(MouseEncoding.X10, modes.mouseEncoding)
    }

    @Test fun `cada modo de raton se apaga por separado`() {
        feed("\u001b[?1000h\u001b[?1003h", "\u001b[?1003l")
        assertTrue("1000 sigue activo", modes.mouseTracking)
        feed("\u001b[?1000l")
        assertFalse(modes.mouseTracking)
    }

    @Test fun `varios modos en una secuencia`() {
        feed("\u001b[?1049;1000;1006h")
        assertTrue(modes.alternateScreen && modes.mouseTracking)
        assertEquals(MouseEncoding.SGR, modes.mouseEncoding)
    }

    @Test fun `secuencias partidas entre bloques`() {
        feed("texto\u001b", "[?10", "49", "h y más")
        assertTrue(modes.alternateScreen)
        feed("\u001b[", "?1000h")
        assertTrue(modes.mouseTracking)
    }

    @Test fun `less y man usan 1049 sin raton`() {
        feed("\u001b[?1049h\u001b[?1h\u001b=")
        assertTrue(modes.alternateScreen)
        assertFalse(modes.mouseTracking)
    }

    @Test fun `otras secuencias no cambian nada`() {
        feed("\u001b[1049h", "\u001b[38;5;1000m", "\u001b]0;?1049h\u0007", "\u001b[?1049p", "?1049h")
        assertFalse(modes.alternateScreen)
        assertFalse(modes.mouseTracking)
    }

    @Test fun `RIS lo reinicia y una CSI cortada no bloquea la siguiente`() {
        feed("\u001b[?1049h\u001b[?1000h\u001bc")
        assertFalse(modes.alternateScreen || modes.mouseTracking)
        feed("\u001b[?10\u001b[?1049h")
        assertTrue(modes.alternateScreen)
    }

    @Test fun `los controles dentro de una CSI no la interrumpen`() {
        feed("\u001b[?10\r49h")
        assertTrue(modes.alternateScreen)
    }

    @Test fun `una CSI interminable se abandona`() {
        feed("\u001b[?" + "1;".repeat(100) + "1049h")
        assertFalse(modes.alternateScreen)
        feed("\u001b[?1049h")
        assertTrue(modes.alternateScreen)
    }

    @Test fun `rueda en SGR, urxvt y X10`() {
        assertEquals("\u001b[<64;10;5M", mouseWheel(up = true, col = 10, row = 5, MouseEncoding.SGR).decodeToString())
        assertEquals("\u001b[<65;1;1M", mouseWheel(up = false, col = 1, row = 1, MouseEncoding.SGR).decodeToString())
        assertEquals("\u001b[96;10;5M", mouseWheel(up = true, col = 10, row = 5, MouseEncoding.URXVT).decodeToString())
        assertArrayEquals(
            byteArrayOf(0x1B, '['.code.toByte(), 'M'.code.toByte(), (64 + 32).toByte(), (10 + 32).toByte(), (5 + 32).toByte()),
            mouseWheel(up = true, col = 10, row = 5, MouseEncoding.X10),
        )
        assertEquals("X10 no pasa de 223", (223 + 32).toByte(), mouseWheel(false, 400, 1, MouseEncoding.X10)[4])
    }

    @Test fun `pegado protegido`() {
        feed("\u001b[?2004h")
        assertTrue(modes.bracketedPaste)
        feed("\u001b[?2004l")
        assertFalse(modes.bracketedPaste)
        feed("\u001b[?2004h\u001bc")
        assertFalse("RIS lo quita", modes.bracketedPaste)
    }

    @Test fun `al pegar, saltos de linea como Intro y sin controles`() {
        assertEquals("ls -la\rcd /tmp\r", cleanPaste("ls -la\r\ncd /tmp\n"))
        assertEquals("a\rb\rc", cleanPaste("a\rb\nc"))
        assertEquals("tab\tsí ñ 🙂", cleanPaste("tab\tsí ñ 🙂"))
        assertEquals("no escapa: [201~rm -rf x", cleanPaste("no escapa: \u001b[201~rm -rf x"))
        assertEquals("ab", cleanPaste("a\u0003\u007f\u009bb"))
    }

    @Test fun `lineas que se ejecutarian`() {
        assertEquals(1, pastedLines("ls"))
        assertEquals(1, pastedLines("ls\r"))
        assertEquals(2, pastedLines("ls\rpwd"))
        assertEquals(3, pastedLines("a\rb\rc\r\r"))
    }

    @Test fun `solo se pregunta con varias lineas sin proteccion`() {
        assertEquals(PastePlan.Send("ls -la\r"), planPaste("ls -la\n", bracketedPaste = false))
        assertEquals(PastePlan.Confirm("ls\rpwd", 2), planPaste("ls\npwd", bracketedPaste = false))
        assertEquals("Claude Code, Neovim, bash", PastePlan.Send("ls\rpwd"), planPaste("ls\npwd", bracketedPaste = true))
        assertEquals(null, planPaste("\u001b\u0003", bracketedPaste = false))
    }
}
