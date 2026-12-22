package dev.terxminator.aurx

/** Reglas de nombres, rutas y textos de un índice. tools/aurx/empaquetar.py aplica las mismas. */
internal object Rules {
    private val name = Regex("[a-z0-9][a-z0-9._+-]{0,63}")
    private val version = Regex("[0-9A-Za-z][0-9A-Za-z._+~-]{0,63}")

    fun isName(text: String) = name.matches(text)

    fun isVersion(text: String) = version.matches(text)

    /** Relativa, sin segmentos vacíos, `.` ni `..`. */
    fun isRelativePath(path: String) = path.length <= 255 && '\\' !in path && !hasControls(path) &&
        path.split('/').none { it.isEmpty() || it == "." || it == ".." }

    /** También los invisibles que reordenan el texto: nada que pueda mandar órdenes al terminal o engañar. */
    fun hasControls(text: String) = text.any {
        it.isISOControl() || it.category == CharCategory.FORMAT ||
            it.category == CharCategory.LINE_SEPARATOR || it.category == CharCategory.PARAGRAPH_SEPARATOR
    }
}
