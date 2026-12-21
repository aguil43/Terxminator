package dev.terxminator.app

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.zip.ZipInputStream

/**
 * El runtime de Neovim (VIMRUNTIME: ayuda, sintaxis, plugins de serie) que viaja en el APK como zip.
 * Se extrae una vez por [version] a `root/<version>/runtime`; la versión cambia con el contenido del
 * zip (tools/nvim/build.sh), así que una actualización de la app con otro runtime lo renueva.
 *
 * Se extrae en una carpeta aparte y después se renombra: un corte a mitad nunca deja un runtime a
 * medias, solo una carpeta temporal que se borra en el siguiente intento.
 */
class NvimRuntime(private val root: File, val version: String, private val open: () -> InputStream) {
    /** Lo que va en VIMRUNTIME. Existe tras [install]. */
    val dir: File get() = File(File(root, version), "runtime")

    /** Extrae el runtime si hace falta y borra los de otras versiones. Bloquea: fuera del hilo principal. */
    @Synchronized
    @Throws(IOException::class)
    fun install(): File {
        val target = File(root, version)
        if (File(target, COMPLETE).isFile) return dir
        root.mkdirs()
        val temporary = File(root, "$TEMPORARY$version")
        temporary.deleteRecursively()
        try {
            open().use { extract(it, File(temporary, "runtime")) }
            File(temporary, COMPLETE).writeText(version)
            target.deleteRecursively()
            if (!temporary.renameTo(target)) throw IOException("No se pudo colocar el runtime en $target")
        } catch (e: IOException) {
            temporary.deleteRecursively()
            throw e
        }
        root.listFiles().orEmpty().filter { it.name != version }.forEach { it.deleteRecursively() }
        return dir
    }

    private companion object {
        const val COMPLETE = ".completo"
        const val TEMPORARY = ".extrayendo-"
    }
}

/** Extrae [zip] en [destination]. Rechaza entradas que salgan de ella o tengan nombres extraños. */
@Throws(IOException::class)
internal fun extract(zip: InputStream, destination: File) {
    destination.mkdirs()
    val base = destination.canonicalFile
    ZipInputStream(zip.buffered()).use { entries ->
        while (true) {
            val entry = entries.nextEntry ?: break
            val file = File(base, safeEntryName(entry.name))
            if (!file.canonicalPath.startsWith(base.path + File.separator)) {
                throw IOException("Entrada fuera del runtime: ${entry.name}")
            }
            if (entry.isDirectory) {
                file.mkdirs()
            } else {
                file.parentFile?.mkdirs()
                file.outputStream().use { entries.copyTo(it) }
            }
        }
    }
}

private fun safeEntryName(name: String): String {
    val segments = name.trimEnd('/').split('/')
    val bad = name.startsWith('/') || '\\' in name || '\u0000' in name ||
        segments.any { it.isEmpty() || it == "." || it == ".." }
    if (bad) throw IOException("Nombre no válido en el runtime: $name")
    return name.trimEnd('/')
}

/**
 * Enlaza en `runtime/parser` cada parser de tree-sitter que trae el APK (`libts_<lengua>.so` en
 * [libDir]) como `<lengua>.so`, donde Neovim los busca. Como Neovim mismo, solo se pueden cargar desde
 * nativeLibraryDir; y como esa carpeta cambia con cada actualización, se rehacen al abrir cada shell.
 */
fun linkParsers(libDir: File, runtime: File): List<String> {
    val parsers = libDir.list().orEmpty()
        .filter { it.startsWith(PARSER_PREFIX) && it.endsWith(".so") }
        .sorted()
        .associateBy { it.removePrefix(PARSER_PREFIX) }
    return linkTools(libDir, File(runtime, "parser"), parsers)
}

private const val PARSER_PREFIX = "libts_"
