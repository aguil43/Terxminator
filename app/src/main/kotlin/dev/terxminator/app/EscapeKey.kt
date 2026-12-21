package dev.terxminator.app

import android.view.InputDevice
import android.view.KeyCharacterMap
import android.view.KeyEvent

/**
 * Esc de un teclado físico, que debe llegar al terminal y no a Android. Sin esto se perdía: SwiftKey ve
 * las teclas físicas antes que termlib y puede quedarse con Escape, y muchos teclados de tableta envían
 * Atrás en su lugar, que Android toma por «volver». El Atrás de la barra de navegación (un dispositivo
 * virtual) y el clic derecho del ratón (que también llega como Atrás) siguen siendo «volver».
 */
object EscapeKey {
    fun isEscape(event: KeyEvent): Boolean = when (event.keyCode) {
        KeyEvent.KEYCODE_ESCAPE -> true
        KeyEvent.KEYCODE_BACK -> event.deviceId != KeyCharacterMap.VIRTUAL_KEYBOARD &&
            event.flags and KeyEvent.FLAG_VIRTUAL_HARD_KEY == 0 &&
            event.isFromSource(InputDevice.SOURCE_KEYBOARD) &&
            !event.isFromSource(InputDevice.SOURCE_MOUSE)
        else -> false
    }

    /** Modificadores para termlib, como libvterm: Shift 1, Alt 2, Ctrl 4. */
    fun modifiers(event: KeyEvent): Int =
        (if (event.isShiftPressed) 1 else 0) or (if (event.isAltPressed) 2 else 0) or (if (event.isCtrlPressed) 4 else 0)
}
