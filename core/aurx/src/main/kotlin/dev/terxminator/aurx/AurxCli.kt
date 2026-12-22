package dev.terxminator.aurx

import java.io.File
import java.io.IOException
import java.util.Locale

/** Entrada y salida de un comando, esté quien esté al otro lado. */
interface AurxIo {
    /** Una línea de stdout. */
    fun out(text: String)

    /** Una línea de stderr. */
    fun err(text: String)

    /** Escribe [question] y devuelve la línea que se responda; vacía si no hay entrada. */
    fun ask(question: String): String

    /** Lanza [AurxCancelled] si ya no hay quien espere el resultado. */
    fun checkCancelled()
}

class AurxCancelled : RuntimeException()

private val PENDING = setOf("install", "list", "remove", "verify")

private val HELP = """
    Uso: aurx [opciones] <orden>

      search [texto]      busca paquetes por nombre o resumen
      inspect <paquete>   muestra los datos de un paquete

    Opciones:
      --index <ruta>      usa ese index.json (con su .sig al lado)
      --key <archivo>     confía además en esa llave pública, solo esta vez
      --help              muestra esta ayuda
""".trimIndent()

private class Usage(message: String) : Exception(message)

class AurxCli(private val engine: AurxEngine) {
    /** [directory] es la carpeta desde la que se llamó. Devuelve el código de salida. */
    fun run(args: List<String>, directory: File, io: AurxIo): Int = try {
        dispatch(args, directory, io)
    } catch (e: Usage) {
        io.err("aurx: ${e.message}. Prueba «aurx --help».")
        Exit.USAGE
    } catch (e: AurxException) {
        io.err("aurx: ${e.message}")
        e.code
    } catch (e: IOException) {
        io.err("aurx: ${e.message}")
        Exit.ERROR
    }

    private fun dispatch(args: List<String>, directory: File, io: AurxIo): Int {
        var index: File? = null
        var key: File? = null
        val words = mutableListOf<String>()
        val rest = args.iterator()

        fun path(option: String): File {
            val value = if (rest.hasNext()) rest.next() else ""
            if (value.isEmpty()) throw Usage("$option necesita una ruta")
            if ("://" in value) throw Usage("$option solo admite rutas de la tablet")
            return File(value).let { if (it.isAbsolute) it else File(directory, value) }
        }

        while (rest.hasNext()) {
            when (val arg = rest.next()) {
                "--help", "-h" -> {
                    io.out(HELP)
                    return Exit.OK
                }
                "--index" -> index = path(arg)
                "--key" -> key = path(arg)
                else -> if (arg.startsWith("-")) throw Usage("opción desconocida: $arg") else words += arg
            }
        }
        if (words.isEmpty()) throw Usage("falta la orden")
        val command = words.first()
        val operands = words.drop(1)
        if (command in PENDING) {
            io.err("aurx: «$command» todavía no está disponible")
            return Exit.USAGE
        }
        fun load() = engine.load(index, key, io::checkCancelled)
        when (command) {
            "search" -> {
                if (operands.size > 1) throw Usage("search admite un solo texto")
                search(load(), operands.firstOrNull().orEmpty(), io)
            }
            "inspect" -> {
                val name = operands.singleOrNull() ?: throw Usage("inspect necesita el nombre de un paquete")
                val entry = load().packages.find { it.name == name }
                    ?: throw AurxException(Exit.ERROR, "No hay ningún paquete «$name»")
                inspect(entry, io)
            }
            else -> throw Usage("orden desconocida: $command")
        }
        return Exit.OK
    }

    private fun search(index: Index, text: String, io: AurxIo) {
        val found = index.packages
            .filter { it.name.contains(text, ignoreCase = true) || it.summary.contains(text, ignoreCase = true) }
            .sortedBy { it.name }
        if (found.isEmpty()) io.out("No se encontró ningún paquete.")
        found.forEach { io.out("${it.name} ${it.version}-${it.revision}  ${it.summary}") }
    }

    private fun inspect(entry: PackageEntry, io: AurxIo) {
        io.out("Paquete: ${entry.name}")
        io.out("Versión: ${entry.version}-${entry.revision}")
        io.out("Tipo: ${entry.type}")
        io.out("Resumen: ${entry.summary}")
        io.out("Licencia: ${entry.license}")
        entry.homepage?.let { io.out("Web: $it") }
        io.out("Descarga: ${size(entry.archive.size)} (instalado: ${size(entry.archive.installedSize)})")
        io.out("SHA-256: ${entry.archive.sha256}")
        if (entry.commands.isNotEmpty()) {
            io.out("Comandos:")
            entry.commands.toSortedMap().forEach { (name, target) -> io.out("  $name -> ~/$target") }
        }
        engine.incompatibility(entry)?.let { io.err("Aviso: $it.") }
    }

    private fun size(bytes: Long): String {
        val spanish = Locale.forLanguageTag("es")
        return when {
            bytes < 1024 -> "$bytes B"
            bytes < 1024 * 1024 -> String.format(spanish, "%.1f KB", bytes / 1024.0)
            else -> String.format(spanish, "%.1f MB", bytes / (1024.0 * 1024))
        }
    }
}
