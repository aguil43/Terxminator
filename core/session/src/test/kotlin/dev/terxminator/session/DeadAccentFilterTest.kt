package dev.terxminator.session

import org.junit.Assert.assertEquals
import org.junit.Test

class DeadAccentFilterTest {
    private fun sent(vararg input: String): String {
        val out = StringBuilder()
        val filter = DeadAccentFilter { out.append(it.toString(Charsets.UTF_8)) }
        input.forEach { filter.accept(it.toByteArray()) }
        return out.toString()
    }

    @Test fun `descarta el acento si llega la letra acentuada`() {
        assertEquals("á", sent("´", "á"))
        assertEquals("É", sent("´", "É"))
        assertEquals("ü", sent("¨", "ü"))
        assertEquals("camión", sent("c", "a", "m", "i", "´", "ó", "n"))
    }

    @Test fun `funciona si el teclado borra el acento antes de la letra`() =
        assertEquals("xá", sent("x", "´", "\u007f", "á"))

    @Test fun `conserva el acento si la letra no lo incluye`() {
        assertEquals("´z", sent("´", "z"))
        assertEquals("´ñ", sent("´", "ñ"))
        assertEquals("´ü", sent("´", "ü"))
        assertEquals("´\r", sent("´", "\r"))
    }

    @Test fun `descarta el acento ante Esc, flechas y Ctrl`() {
        assertEquals("\u001b", sent("´", "\u001b"))
        assertEquals("\u001bOA", sent("´", "\u001bOA"))
        assertEquals("\u0017", sent("¨", "\u0017"))
    }

    @Test fun `repetir el acento lo escribe una vez`() = assertEquals("´a", sent("´", "´", "a"))

    @Test fun `no altera el resto de la entrada`() {
        assertEquals("~/`^ñá", sent("~", "/", "`", "^", "ñ", "á"))
        assertEquals("x\u007f\u001b[A", sent("x", "\u007f", "\u001b[A"))
        assertEquals("", sent())
    }

    @Test fun `cambia la tilde y el circunflejo tipográficos por los de la shell`() {
        assertEquals("ls ~/x", sent("l", "s", " ", "\u02dc", "/", "x"))
        assertEquals("^", sent("\u02c6"))
        assertEquals("´~", sent("´", "\u02dc"))
    }
}
