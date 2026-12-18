package dev.terxminator.app

import android.view.KeyEvent

/**
 * Atajos de teclado físico, con dos modificadores equivalentes:
 * - Meta (Windows, Cmd), como en qtile. Algunos sistemas se la quedan y no la entregan a la app.
 * - Ctrl+Shift, como en kitty: un terminal clásico no distingue esas combinaciones, así que apenas
 *   le quitan nada a Neovim.
 */
enum class Shortcut {
    NEW_TERMINAL, NEXT_ARRANGEMENT, NEXT_WINDOW, PREVIOUS_WINDOW;

    companion object {
        fun of(event: KeyEvent): Shortcut? = of(
            event.keyCode, event.isMetaPressed, event.isCtrlPressed, event.isShiftPressed, event.isAltPressed,
        )

        fun of(keyCode: Int, meta: Boolean, ctrl: Boolean, shift: Boolean, alt: Boolean): Shortcut? {
            val withMeta = meta && !ctrl
            val withCtrlShift = ctrl && shift && !meta
            if (alt || !(withMeta || withCtrlShift)) return null
            return when (keyCode) {
                KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> NEW_TERMINAL.takeIf { withCtrlShift || !shift }
                // L además de Tab, por si el sistema también se queda con Tab.
                KeyEvent.KEYCODE_TAB, KeyEvent.KEYCODE_L -> NEXT_ARRANGEMENT.takeIf { shift }
                KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_DOWN -> NEXT_WINDOW.takeIf { shift }
                KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_UP -> PREVIOUS_WINDOW.takeIf { shift }
                else -> null
            }
        }
    }
}
