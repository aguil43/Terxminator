package dev.terxminator.app

import android.content.res.Configuration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class KeyboardPolicyTest {
    @Test fun `solo se reserva con teclado fisico y la opcion activada`() {
        for (avoid in listOf(true, false)) for (physical in listOf(true, false)) {
            val policy = KeyboardPolicy(avoid, physical, openedByHand = false)
            assertEquals(avoid && physical, policy.onDemand)
            assertEquals(!(avoid && physical), policy.showOnScreen)
        }
    }

    @Test fun `abrirlo a mano lo muestra aunque haya teclado fisico`() {
        assertTrue(KeyboardPolicy(avoidWithPhysical = true, physicalConnected = true, openedByHand = true).showOnScreen)
    }

    @Test fun `un teclado plegado o numerico no cuenta como fisico`() {
        val shown = Configuration.HARDKEYBOARDHIDDEN_NO
        assertTrue(isPhysicalKeyboard(Configuration.KEYBOARD_QWERTY, shown))
        assertFalse(isPhysicalKeyboard(Configuration.KEYBOARD_QWERTY, Configuration.HARDKEYBOARDHIDDEN_YES))
        assertFalse(isPhysicalKeyboard(Configuration.KEYBOARD_12KEY, shown))
        assertFalse(isPhysicalKeyboard(Configuration.KEYBOARD_NOKEYS, shown))
    }
}
