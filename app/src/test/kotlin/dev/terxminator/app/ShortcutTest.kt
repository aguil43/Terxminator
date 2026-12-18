package dev.terxminator.app

import android.view.KeyEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ShortcutTest {
    @Test fun `cada tecla tiene su atajo`() {
        assertEquals(Shortcut.NEW_TERMINAL, Shortcut.of(KeyEvent.KEYCODE_ENTER))
        assertEquals(Shortcut.CLOSE_WINDOW, Shortcut.of(KeyEvent.KEYCODE_W))
        assertEquals(Shortcut.NEXT_ARRANGEMENT, Shortcut.of(KeyEvent.KEYCODE_TAB))
        assertEquals(Shortcut.NEXT_ARRANGEMENT, Shortcut.of(KeyEvent.KEYCODE_L))
        assertEquals(Shortcut.NEXT_WINDOW, Shortcut.of(KeyEvent.KEYCODE_DPAD_RIGHT))
        assertEquals(Shortcut.PREVIOUS_WINDOW, Shortcut.of(KeyEvent.KEYCODE_DPAD_UP))
    }

    @Test fun `las demas siguen su camino`() = assertNull(Shortcut.of(KeyEvent.KEYCODE_C))
}
