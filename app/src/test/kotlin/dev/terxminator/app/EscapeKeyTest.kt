package dev.terxminator.app

import android.view.InputDevice
import android.view.KeyCharacterMap
import android.view.KeyEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class) // KeyEvent de verdad, con su origen y modificadores
@Config(sdk = [31])
class EscapeKeyTest {
    private fun key(
        code: Int,
        device: Int = 7,
        source: Int = InputDevice.SOURCE_KEYBOARD,
        flags: Int = 0,
        meta: Int = 0,
    ) = KeyEvent(0, 0, KeyEvent.ACTION_DOWN, code, 0, meta, device, 1, flags, source)

    @Test fun `Esc de cualquier teclado va al terminal`() {
        assertTrue(EscapeKey.isEscape(key(KeyEvent.KEYCODE_ESCAPE)))
        assertTrue(EscapeKey.isEscape(key(KeyEvent.KEYCODE_ESCAPE, device = KeyCharacterMap.VIRTUAL_KEYBOARD)))
    }

    @Test fun `el Atras de un teclado fisico es su Esc`() =
        assertTrue(EscapeKey.isEscape(key(KeyEvent.KEYCODE_BACK)))

    @Test fun `el Atras de la barra de navegacion sigue siendo volver`() {
        assertFalse(EscapeKey.isEscape(key(KeyEvent.KEYCODE_BACK, device = KeyCharacterMap.VIRTUAL_KEYBOARD)))
        assertFalse(EscapeKey.isEscape(key(KeyEvent.KEYCODE_BACK, flags = KeyEvent.FLAG_VIRTUAL_HARD_KEY)))
    }

    @Test fun `el clic derecho del raton sigue siendo volver`() =
        assertFalse(EscapeKey.isEscape(key(KeyEvent.KEYCODE_BACK, source = InputDevice.SOURCE_MOUSE)))

    @Test fun `las demas teclas no`() = assertFalse(EscapeKey.isEscape(key(KeyEvent.KEYCODE_LEFT_BRACKET)))

    @Test fun `lleva los modificadores como libvterm`() {
        assertEquals(0, EscapeKey.modifiers(key(KeyEvent.KEYCODE_ESCAPE)))
        assertEquals(1, EscapeKey.modifiers(key(KeyEvent.KEYCODE_ESCAPE, meta = KeyEvent.META_SHIFT_ON)))
        assertEquals(2, EscapeKey.modifiers(key(KeyEvent.KEYCODE_ESCAPE, meta = KeyEvent.META_ALT_ON)))
        assertEquals(6, EscapeKey.modifiers(key(KeyEvent.KEYCODE_ESCAPE, meta = KeyEvent.META_CTRL_ON or KeyEvent.META_ALT_ON)))
    }
}
