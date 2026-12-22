package dev.terxminator.aurx

/**
 * Comprueba la forma de una expresión de licencia SPDX (`MIT`, `GPL-2.0+ OR (MIT AND Zlib)`…), no que los
 * identificadores estén en la lista de SPDX, que cambia.
 */
internal object Spdx {
    private val token = Regex("""\(|\)|[^\s()]+""")
    private val id = Regex("[A-Za-z0-9.-]+")
    private val simple = Regex("""[A-Za-z0-9.-]+\+?|(DocumentRef-[A-Za-z0-9.-]+:)?LicenseRef-[A-Za-z0-9.-]+""")
    private val operators = setOf("AND", "OR", "WITH")

    fun isValid(expression: String): Boolean {
        if (expression.length > 256 || expression.any { it.isWhitespace() && it != ' ' }) return false
        val tokens = token.findAll(expression).map { it.value }.toList()
        var at = 0
        fun next(expected: String) = (tokens.getOrNull(at) == expected).also { if (it) at++ }

        fun expression(): Boolean {
            fun factor(): Boolean {
                if (next("(")) return expression() && next(")")
                val license = tokens.getOrNull(at++) ?: return false
                if (license in operators || !simple.matches(license)) return false
                if (!next("WITH")) return true
                val exception = tokens.getOrNull(at++) ?: return false
                return exception !in operators && id.matches(exception)
            }
            do {
                do {
                    if (!factor()) return false
                } while (next("AND"))
            } while (next("OR"))
            return true
        }
        return expression() && at == tokens.size
    }
}
