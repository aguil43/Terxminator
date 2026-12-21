package dev.terxminator.app

import android.view.KeyEvent

/**
 * Atajos de teclado físico, todos con Ctrl+Shift, como en kitty: un terminal clásico no distingue esas
 * combinaciones, así que apenas le quitan nada a Neovim. Con la tecla Windows no llegaban a la app en
 * la tablet Huawei de pruebas.
 */
enum class Shortcut {
    NEW_TERMINAL, CLOSE_WINDOW, NEXT_ARRANGEMENT, NEXT_WINDOW, PREVIOUS_WINDOW, COPY, PASTE;

    companion object {
        fun of(event: KeyEvent): Shortcut? =
            if (event.isCtrlPressed && event.isShiftPressed && !event.isAltPressed && !event.isMetaPressed) {
                of(event.keyCode)
            } else {
                null
            }

        /** Con Ctrl+Shift ya pulsadas. */
        fun of(keyCode: Int): Shortcut? = when (keyCode) {
            KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> NEW_TERMINAL
            KeyEvent.KEYCODE_W -> CLOSE_WINDOW
            KeyEvent.KEYCODE_TAB, KeyEvent.KEYCODE_L -> NEXT_ARRANGEMENT
            KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_DOWN -> NEXT_WINDOW
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_UP -> PREVIOUS_WINDOW
            KeyEvent.KEYCODE_C -> COPY
            KeyEvent.KEYCODE_V -> PASTE
            else -> null
        }
    }
}
