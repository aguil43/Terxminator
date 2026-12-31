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

    /** Si hay alguien que pueda contestar: stdin y stdout del cliente son un terminal. */
    val interactive: Boolean

    /** Escribe [question] y devuelve la línea que se responda; vacía si no hay entrada. */
    fun ask(question: String): String

    /** Lanza [AurxCancelled] si ya no hay quien espere el resultado. */
    fun checkCancelled()

    /**
     * Si se cancela mientras tanto, se llama a [close] desde otro hilo, para desbloquear lo que esté
     * esperando; ya cancelado, se llama al momento. Cerrar lo que devuelve lo desregistra.
     */
    fun onCancel(close: () -> Unit): AutoCloseable = AutoCloseable {}

    /** Reescribe la línea de estado, en stderr; vacía, la borra. */
    fun status(text: String) = Unit
}

class AurxCancelled : RuntimeException()

private val HELP = """
    Uso: aurx [opciones] <orden>

      search [texto]      busca paquetes por nombre o resumen
      inspect <paquete>   muestra los datos de un paquete
      install <paquete>   instala, repara o actualiza un paquete
      list                muestra los paquetes instalados
      remove <paquete>    desinstala un paquete
      verify [paquete]    comprueba los archivos instalados

    Opciones:
      --index <ruta|url>  usa ese index.json, de la tablet o https (con su .sig al lado)
      --key <archivo>     confía además en esa llave pública, solo esta vez
      --backup            con install: respalda sin preguntar lo que haya que reemplazar
      --help              muestra esta ayuda

    Sin --index se usa el repositorio aurx-ports: https://github.com/aguil43/aurx-ports
""".trimIndent()

private class Usage(message: String) : Exception(message)

/** [repository] es el que se usa sin --index. */
class AurxCli(
    private val engine: AurxEngine,
    private val packages: AurxPackages,
    private val https: Https = Https(),
    private val repository: Repository = DEFAULT_REPOSITORY,
) {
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
        var indexArgument: String? = null
        var key: File? = null
        var backup = false
        val words = mutableListOf<String>()
        val rest = args.iterator()

        fun value(option: String): String {
            val value = if (rest.hasNext()) rest.next() else ""
            if (value.isEmpty()) throw Usage("$option necesita una ruta")
            return value
        }
        fun file(value: String) = File(value).let { if (it.isAbsolute) it else File(directory, value) }

        while (rest.hasNext()) {
            when (val arg = rest.next()) {
                "--help", "-h" -> {
                    io.out(HELP)
                    return Exit.OK
                }
                "--index" -> indexArgument = value(arg)
                "--key" -> {
                    val path = value(arg)
                    if ("://" in path) throw Usage("--key solo admite rutas de la tablet")
                    key = file(path)
                }
                "--backup" -> backup = true
                else -> if (arg.startsWith("-")) throw Usage("opción desconocida: $arg") else words += arg
            }
        }
        if (words.isEmpty()) throw Usage("falta la orden")
        val command = words.first()
        val operands = words.drop(1)
        if (backup && command != "install") throw Usage("--backup solo vale con install")
        val chosen = indexArgument ?: repository.url
        val index = if ("://" in chosen) {
            val url = indexUrl(chosen) ?: throw Usage(
                "--index solo admite una ruta de la tablet o https://…/index.json, sin usuario, ? ni #",
            )
            IndexLocation(HttpsSource(url, io, https), "index.json", chosen, repository.takeIf { indexArgument == null })
        } else {
            val file = file(chosen)
            IndexLocation(
                FolderSource(file.absoluteFile.parentFile ?: File("/")), file.name, file.path,
                repository.takeIf { indexArgument == null },
            )
        }
        fun load() = engine.load(index, key, io::checkCancelled)
        fun name() = operands.singleOrNull() ?: throw Usage("$command necesita el nombre de un paquete")
        when (command) {
            "search" -> {
                if (operands.size > 1) throw Usage("search admite un solo texto")
                search(load(), operands.firstOrNull().orEmpty(), io)
            }
            "inspect" -> {
                val name = name()
                val entry = load().packages.find { it.name == name }
                    ?: throw AurxException(Exit.ERROR, "No hay ningún paquete «$name»")
                inspect(entry, io)
            }
            "install" -> packages.install(name(), index, key, backup, io)
            "remove" -> packages.remove(name(), io)
            "list" -> {
                if (operands.isNotEmpty()) throw Usage("list no admite nada más")
                packages.list(io)
            }
            "verify" -> {
                if (operands.size > 1) throw Usage("verify admite un solo paquete")
                return packages.verify(operands.firstOrNull(), io)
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
        io.out("Descarga: ${formatSize(entry.archive.size)} (instalado: ${formatSize(entry.archive.installedSize)})")
        io.out("SHA-256: ${entry.archive.sha256}")
        if (entry.commands.isNotEmpty()) {
            io.out("Comandos:")
            entry.commands.toSortedMap().forEach { (name, target) -> io.out("  $name -> ~/$target") }
        }
        engine.incompatibility(entry)?.let { io.err("Aviso: $it.") }
    }
}

internal fun formatSize(bytes: Long): String {
    val spanish = Locale.forLanguageTag("es")
    return when {
        bytes < 1024 -> "$bytes B"
        bytes < 1024 * 1024 -> String.format(spanish, "%.1f KB", bytes / 1024.0)
        else -> String.format(spanish, "%.1f MB", bytes / (1024.0 * 1024))
    }
}
