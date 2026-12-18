package dev.terxminator.app.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class StickyModifiersTest {
    private val modifiers = StickyModifiers()

    @Test fun `un toque dura una sola tecla`() {
        modifiers.ctrl = modifiers.ctrl.tapped()
        assertEquals(4, modifiers.mask)
        modifiers.clearTransients()
        assertEquals(0, modifiers.mask)
    }

    @Test fun `otro toque lo desactiva, tambien si estaba fijo`() {
        assertEquals(StickyState.OFF, StickyState.ONCE.tapped())
        assertEquals(StickyState.OFF, StickyState.LOCKED.tapped())
    }

    @Test fun `fijo sigue activo tras varias teclas y se combina`() {
        modifiers.ctrl = StickyState.LOCKED
        modifiers.alt = StickyState.ONCE
        assertEquals(6, modifiers.mask)
        repeat(3) { modifiers.clearTransients() }
        assertEquals(4, modifiers.mask)
    }
}
