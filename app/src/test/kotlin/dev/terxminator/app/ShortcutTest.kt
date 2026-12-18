package dev.terxminator.app

import android.view.KeyEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ShortcutTest {
    @Test fun `Meta Enter abre un terminal`() =
        assertEquals(Shortcut.NEW_TERMINAL, Shortcut.of(KeyEvent.KEYCODE_ENTER, shift = false))

    @Test fun `la disposicion y el foco necesitan Shift`() {
        assertEquals(Shortcut.NEXT_ARRANGEMENT, Shortcut.of(KeyEvent.KEYCODE_TAB, shift = true))
        assertEquals(Shortcut.NEXT_WINDOW, Shortcut.of(KeyEvent.KEYCODE_DPAD_RIGHT, shift = true))
        assertEquals(Shortcut.PREVIOUS_WINDOW, Shortcut.of(KeyEvent.KEYCODE_DPAD_UP, shift = true))
        assertNull(Shortcut.of(KeyEvent.KEYCODE_TAB, shift = false))
        assertNull(Shortcut.of(KeyEvent.KEYCODE_DPAD_RIGHT, shift = false))
    }

    @Test fun `las demas teclas siguen su camino`() = assertNull(Shortcut.of(KeyEvent.KEYCODE_A, shift = true))
}
