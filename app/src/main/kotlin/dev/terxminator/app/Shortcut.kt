package dev.terxminator.app

import android.view.KeyEvent

/**
 * Atajos de teclado físico con la tecla Meta (Windows, Cmd o Buscar). Salvo Meta+Enter llevan Shift:
 * el sistema de la tablet ya usa muchas combinaciones de Meta sola y no las entrega a la app.
 */
enum class Shortcut {
    NEW_TERMINAL, NEXT_ARRANGEMENT, NEXT_WINDOW, PREVIOUS_WINDOW;

    companion object {
        fun of(event: KeyEvent): Shortcut? =
            if (event.isMetaPressed && !event.isCtrlPressed && !event.isAltPressed) {
                of(event.keyCode, event.isShiftPressed)
            } else {
                null
            }

        /** Con Meta ya pulsada. */
        fun of(keyCode: Int, shift: Boolean): Shortcut? = when (keyCode) {
            KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> NEW_TERMINAL.takeUnless { shift }
            KeyEvent.KEYCODE_TAB -> NEXT_ARRANGEMENT.takeIf { shift }
            KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_DOWN -> NEXT_WINDOW.takeIf { shift }
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_UP -> PREVIOUS_WINDOW.takeIf { shift }
            else -> null
        }
    }
}
