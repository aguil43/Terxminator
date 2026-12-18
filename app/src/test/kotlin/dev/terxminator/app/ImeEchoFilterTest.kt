package dev.terxminator.app

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ImeEchoFilterTest {
    private val filter = ImeEchoFilter()

    private fun imeText() = filter.onInputProcessed()
    private fun imeKey(code: Int) = filter.key(code, 0, fromIme = true).also { filter.onInputProcessed() }
    private fun returned(code: Int, time: Long) =
        filter.key(code, time, fromIme = false).also { if (!it) filter.onInputProcessed() }

    @Test fun `descarta la letra que el teclado ya escribio`() {
        filter.press(A, 1, isText = true)
        imeText()
        assertTrue(returned(A, 1))
    }

    @Test fun `descarta el borrado que el teclado ya envio, tambien al mantenerlo`() {
        for (time in 1L..3L) {
            filter.press(DEL, time, isText = false)
            assertFalse(imeKey(DEL))
            assertTrue(returned(DEL, time))
        }
    }

    @Test fun `deja pasar las teclas que el teclado no escribio`() {
        filter.press(A, 1, isText = true)
        assertFalse(returned(A, 1))
        filter.press(ENTER, 2, isText = false)
        assertFalse(returned(ENTER, 2))
    }

    @Test fun `al escribir rapido cada letra se empareja con la suya`() {
        filter.press(A, 1, isText = true)
        filter.press(B, 2, isText = true)
        imeText()
        assertTrue(returned(A, 1))
        imeText()
        assertTrue(returned(B, 2))
    }

    @Test fun `una letra directa no hace descartar la siguiente`() {
        filter.press(A, 1, isText = true)
        filter.press(B, 2, isText = true)
        assertFalse(returned(A, 1))
        assertFalse(returned(B, 2))
    }

    @Test fun `el texto de una letra no descarta el Enter pulsado a la vez`() {
        filter.press(A, 1, isText = true)
        filter.press(ENTER, 2, isText = false)
        imeText()
        assertFalse(returned(ENTER, 2))
    }

    @Test fun `una pulsacion antigua sin respuesta no desplaza a las siguientes`() {
        filter.press(A, 1, isText = true)
        filter.press(B, 5000, isText = true)
        imeText()
        assertTrue(returned(B, 5000))
    }

    @Test fun `el teclado en pantalla sin pulsacion fisica no se filtra`() {
        imeText()
        assertFalse(imeKey(DEL))
        assertFalse(imeKey(DEL))
    }

    private companion object {
        const val A = 29
        const val B = 30
        const val ENTER = 66
        const val DEL = 67
    }
}
