package dev.terxminator.app

import android.view.KeyEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ShortcutTest {
    private fun meta(key: Int, shift: Boolean = false) = Shortcut.of(key, meta = true, ctrl = false, shift = shift, alt = false)
    private fun ctrl(key: Int, shift: Boolean) = Shortcut.of(key, meta = false, ctrl = true, shift = shift, alt = false)

    @Test fun `Meta Enter y Ctrl Shift Enter abren un terminal`() {
        assertEquals(Shortcut.NEW_TERMINAL, meta(KeyEvent.KEYCODE_ENTER))
        assertEquals(Shortcut.NEW_TERMINAL, ctrl(KeyEvent.KEYCODE_ENTER, shift = true))
    }

    @Test fun `la disposicion y el foco necesitan Shift con las dos teclas`() {
        for (press in listOf<(Int, Boolean) -> Shortcut?>(::meta, ::ctrl)) {
            assertEquals(Shortcut.NEXT_ARRANGEMENT, press(KeyEvent.KEYCODE_TAB, true))
            assertEquals(Shortcut.NEXT_ARRANGEMENT, press(KeyEvent.KEYCODE_L, true))
            assertEquals(Shortcut.NEXT_WINDOW, press(KeyEvent.KEYCODE_DPAD_RIGHT, true))
            assertEquals(Shortcut.PREVIOUS_WINDOW, press(KeyEvent.KEYCODE_DPAD_UP, true))
            assertNull(press(KeyEvent.KEYCODE_TAB, false))
            assertNull(press(KeyEvent.KEYCODE_DPAD_RIGHT, false))
        }
    }

    @Test fun `lo que usa el terminal sigue su camino`() {
        assertNull(ctrl(KeyEvent.KEYCODE_L, shift = false)) // limpiar pantalla
        assertNull(ctrl(KeyEvent.KEYCODE_ENTER, shift = false))
        assertNull(ctrl(KeyEvent.KEYCODE_C, shift = true))
        assertNull(Shortcut.of(KeyEvent.KEYCODE_ENTER, meta = false, ctrl = false, shift = true, alt = false))
    }
}
