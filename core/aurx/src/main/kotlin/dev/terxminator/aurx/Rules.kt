package dev.terxminator.aurx

/** Reglas de nombres, rutas y textos de un índice. tools/reglas.py de aurx-ports aplica las mismas. */
internal object Rules {
    private val name = Regex("[a-z0-9][a-z0-9._+-]{0,63}")
    private val version = Regex("[0-9A-Za-z][0-9A-Za-z._+~-]{0,63}")

    private val sha256 = Regex("[0-9a-f]{64}")

    fun isSha256(text: String) = sha256.matches(text)

    fun isName(text: String) = name.matches(text)

    fun isVersion(text: String) = version.matches(text)

    /** Sitios de `~` que un paquete no puede tocar, ni creando un archivo donde va una de sus carpetas. */
    private val reserved = listOf(".ssh", ".local/bin", STATE_IN_HOME)

    fun isReserved(path: String) = reserved.any { path == it || path.startsWith("$it/") || it.startsWith("$path/") }

    /** Relativa, sin segmentos vacíos, `.` ni `..`. */
    fun isRelativePath(path: String, max: Int = 255) = path.length <= max && '\\' !in path && !hasControls(path) &&
        path.split('/').none { it.isEmpty() || it == "." || it == ".." }

    /** También los invisibles que reordenan el texto: nada que pueda mandar órdenes al terminal o engañar. */
    fun hasControls(text: String) = text.any {
        it.isISOControl() || it.category == CharCategory.FORMAT ||
            it.category == CharCategory.LINE_SEPARATOR || it.category == CharCategory.PARAGRAPH_SEPARATOR
    }
}
