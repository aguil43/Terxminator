package dev.terxminator.aurx

/** Códigos de salida de `aurx`. */
object Exit {
    const val OK = 0
    const val ERROR = 1
    const val USAGE = 2
    const val UNTRUSTED = 4 // firma, hash o índice antiguo
}

/** Un fallo que se cuenta al usuario tal cual, con su código de salida. */
class AurxException(val code: Int, message: String) : Exception(message)
