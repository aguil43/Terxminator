package dev.terxminator.app

import android.annotation.SuppressLint
import android.content.Context
import android.view.KeyEvent
import android.widget.FrameLayout

/** Raíz de la pantalla que ve las teclas físicas antes que el teclado en pantalla (SwiftKey). */
@SuppressLint("ViewConstructor") // solo se crea desde código
class KeyRoot(context: Context, private val onKey: (KeyEvent) -> Boolean) : FrameLayout(context) {
    override fun dispatchKeyEventPreIme(event: KeyEvent) = onKey(event) || super.dispatchKeyEventPreIme(event)
}
