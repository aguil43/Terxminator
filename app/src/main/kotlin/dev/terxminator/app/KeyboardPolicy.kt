package dev.terxminator.app

import android.content.res.Configuration
import android.view.InputDevice

/**
 * Cuándo se abre el teclado en pantalla sobre un terminal. Solo decide si se ve su panel: el terminal
 * sigue conectado a él, que es quien pone la ñ y los acentos del teclado físico.
 */
data class KeyboardPolicy(
    /** Preferencia del usuario: con teclado físico, no abrir el de pantalla. */
    val avoidWithPhysical: Boolean,
    val physicalConnected: Boolean,
    /** Abierto a mano con su tecla, hasta que se cierre. */
    val openedByHand: Boolean,
) {
    /** El de pantalla no se abre solo; hace falta una tecla para pedirlo. */
    val onDemand: Boolean get() = avoidWithPhysical && physicalConnected

    val showOnScreen: Boolean get() = !onDemand || openedByHand
}

/** [keyboard] y [hidden]: los campos keyboard y hardKeyboardHidden de [Configuration]. */
internal fun isPhysicalKeyboard(keyboard: Int, hidden: Int): Boolean =
    keyboard == Configuration.KEYBOARD_QWERTY && hidden != Configuration.HARDKEYBOARDHIDDEN_YES

/** Para el registro: qué teclados completos ve Android, por si uno no se detecta. */
internal fun describeKeyboards(configuration: Configuration): String {
    val devices = InputDevice.getDeviceIds().toList().mapNotNull(InputDevice::getDevice)
        .filter { !it.isVirtual && it.keyboardType == InputDevice.KEYBOARD_TYPE_ALPHABETIC }
    return "keyboard=${configuration.keyboard} oculto=${configuration.hardKeyboardHidden} " +
        "dispositivos=${devices.map { it.name }}"
}
