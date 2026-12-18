package dev.terxminator.app.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.connectbot.terminal.ModifierManager

enum class StickyState { OFF, ONCE, LOCKED }

/** Ctrl y Alt de la barra de teclas. termlib los aplica también a lo que se escribe con el teclado. */
class StickyModifiers(private val onInputProcessed: () -> Unit = {}) : ModifierManager {
    var ctrl by mutableStateOf(StickyState.OFF)
    var alt by mutableStateOf(StickyState.OFF)

    override fun isCtrlActive() = ctrl != StickyState.OFF
    override fun isAltActive() = alt != StickyState.OFF
    override fun isShiftActive() = false

    /** termlib lo llama después de cada tecla o texto enviado, en el mismo instante. */
    override fun clearTransients() {
        onInputProcessed()
        if (ctrl == StickyState.ONCE) ctrl = StickyState.OFF
        if (alt == StickyState.ONCE) alt = StickyState.OFF
    }

    /** También los fijos: al cambiar de ventana, un Ctrl olvidado actuaría sobre otro servidor. */
    fun release() {
        ctrl = StickyState.OFF
        alt = StickyState.OFF
    }

    /** Máscara de modificadores de libvterm. */
    val mask: Int get() = (if (isAltActive()) ALT else 0) or (if (isCtrlActive()) CTRL else 0)

    private companion object {
        const val ALT = 2
        const val CTRL = 4
    }
}

/** Un toque lo activa para la siguiente tecla; otro lo desactiva, también si estaba fijo. */
fun StickyState.tapped() = if (this == StickyState.OFF) StickyState.ONCE else StickyState.OFF
