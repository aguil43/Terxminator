package dev.terxminator.app

import android.view.KeyEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class) // KeyEvent de verdad, con sus modificadores
@Config(sdk = [31])
class ShortcutTest {
    @Test fun `cada tecla tiene su atajo`() {
        assertEquals(Shortcut.NEW_TERMINAL, Shortcut.of(KeyEvent.KEYCODE_ENTER))
        assertEquals(Shortcut.CLOSE_WINDOW, Shortcut.of(KeyEvent.KEYCODE_W))
        assertEquals(Shortcut.NEXT_ARRANGEMENT, Shortcut.of(KeyEvent.KEYCODE_TAB))
        assertEquals(Shortcut.NEXT_ARRANGEMENT, Shortcut.of(KeyEvent.KEYCODE_L))
        assertEquals(Shortcut.NEXT_WINDOW, Shortcut.of(KeyEvent.KEYCODE_DPAD_RIGHT))
        assertEquals(Shortcut.PREVIOUS_WINDOW, Shortcut.of(KeyEvent.KEYCODE_DPAD_UP))
        assertEquals(Shortcut.COPY, Shortcut.of(KeyEvent.KEYCODE_C))
        assertEquals(Shortcut.PASTE, Shortcut.of(KeyEvent.KEYCODE_V))
    }

    @Test fun `las demas siguen su camino`() = assertNull(Shortcut.of(KeyEvent.KEYCODE_X))

    /** Ctrl+V sin Shift es de los programas: bloque visual en Neovim, carácter literal en la shell. */
    @Test fun `Ctrl+V sin Shift no pega`() {
        val ctrlV = KeyEvent(0, 0, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_V, 0, KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON)
        assertNull(Shortcut.of(ctrlV))
    }
}
