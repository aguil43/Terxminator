package dev.terxminator.aurx

import dev.terxminator.session.local.HomePaths
import java.io.File
import java.io.IOException
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale
import java.util.UUID
import java.util.concurrent.locks.ReentrantLock

/**
 * Los paquetes instalados en [home]; el registro, la transacción en curso y los enlaces internos van en
 * [state]. [client] es libaurx.so, que cambia de sitio al actualizar la app; [reservedCommands], los
 * programas de la app; [systemPath], las carpetas de programas de Android. [checkpoint] se llama antes de
 * cada cambio en disco: los tests lo usan para fallar ahí.
 */
class AurxPackages(
    private val engine: AurxEngine,
    private val home: File,
    private val state: File,
    client: () -> File,
    private val reservedCommands: Set<String>,
    private val systemPath: List<File>,
    private val clock: () -> LocalDateTime = LocalDateTime::now,
    private val checkpoint: () -> Unit = {},
    private val nanos: () -> Long = System::nanoTime,
) {
    private val paths = HomePaths(home.toPath())
    private val store = InstalledStore(File(state, "installed.json"))
    private val links = CommandLinks(paths, File(state, "commands"), client, checkpoint)
    private val transaction = InstallTransaction(paths, state, store, links, ::stamp, checkpoint)
    private val lock = ReentrantLock()

    /**
     * Al abrir una shell: termina o deshace lo que quedara a medias y rehace los enlaces de los comandos.
     * Devuelve lo que haya que anotar. Si hay un cambio en curso, no hace nada.
     */
    @Throws(IOException::class, AurxException::class)
    fun openShell(): List<String> {
        if (!lock.tryLock()) return emptyList()
        try {
            val notes = mutableListOf<String>()
            prepare(notes)
            val commands = store.read().packages.flatMap { it.commands.toList() }.toMap()
            // También los que sobren de una desinstalación que no pudo quitarlos.
            (commands.keys + links.names()).forEach { name -> links.trySync(name, commands[name])?.let { notes += it } }
            return notes
        } finally {
            lock.unlock()
        }
    }

    fun install(name: String, index: IndexLocation?, key: File?, backup: Boolean, io: AurxIo) = exclusive(io) {
        val repository = engine.load(index, key, io::checkCancelled)
        val entry = repository.packages.find { it.name == name } ?: fail("No hay ningún paquete «$name»")
        engine.incompatibility(entry)?.let { fail("No se instala: $it") }
        val installed = store.read()
        val old = installed.find(name)
        val version = "${entry.version}-${entry.revision}"
        if (old != null && "${old.version}-${old.revision}" == version && old.files.all(::isIntact)) {
            old.commands.forEach { (command, target) -> links.trySync(command, target)?.let(io::err) }
            io.out("$name $version ya está instalado.")
            return@exclusive
        }

        val id = UUID.randomUUID().toString()
        val staging = transaction.staging(id)
        val notes = mutableListOf<String>()
        try {
            val payloads = Progress(name, entry.archive.size, io, nanos).use { progress ->
                extractPackage(engine.source(index), entry, staging, io::checkCancelled, downloaded = progress::update)
            }
            val plan = planner(installed, name)
                .install(entry, repository.repository, payloads, clock().toInstant(ZoneOffset.UTC).truncatedTo(ChronoUnit.SECONDS).toString())
            if (plan.blockers.isNotEmpty()) {
                plan.blockers.forEach { io.err("  $it") }
                throw AurxException(Exit.CONFLICT, "No se puede instalar $name; no se ha cambiado nada")
            }
            if (plan.confirm.isNotEmpty() && !backup) confirm(plan.confirm, io)
            if (old != null && "${old.version}-${old.revision}" != version) {
                io.out("$name ${old.version}-${old.revision} → $version")
            }
            val others = installed.packages.filter { it.name != name }
            apply(id, name, plan, Installed(id, others + plan.record!!), notes, io)
        } catch (e: Throwable) {
            // Con el diario escrito, staging es suyo: puede hacer falta para terminar de deshacer.
            if (e is Exception && !File(state, "transaction.json").exists()) deleteTree(staging)
            notes.forEach(io::err)
            throw e
        }
        notes.forEach(io::out)
        io.out("Instalado $name $version.")
    }

    fun remove(name: String, io: AurxIo) = exclusive(io) {
        val installed = store.read()
        if (installed.find(name) == null) fail("$name no está instalado")
        val id = UUID.randomUUID().toString()
        val plan = planner(installed, name).remove()
        val notes = mutableListOf<String>()
        try {
            apply(id, name, plan, Installed(id, installed.packages.filter { it.name != name }), notes, io)
        } catch (e: Exception) {
            notes.forEach(io::err)
            throw e
        }
        notes.forEach(io::out)
        io.out("Desinstalado $name.")
    }

    fun list(io: AurxIo) = exclusive(io) {
        val packages = store.read().packages
        if (packages.isEmpty()) io.out("No hay ningún paquete instalado.")
        packages.sortedBy { it.name }.forEach { io.out("${it.name} ${it.version}-${it.revision}  ${it.repository}") }
    }

    /** Devuelve el código de salida. */
    fun verify(name: String?, io: AurxIo): Int = exclusive(io) {
        val installed = store.read()
        val packages = if (name == null) {
            installed.packages.sortedBy { it.name }
        } else {
            listOf(installed.find(name) ?: fail("$name no está instalado"))
        }
        if (packages.isEmpty()) io.out("No hay ningún paquete instalado.")
        var correct = true
        fun report(state: String, what: String) {
            if (state != "correcto") correct = false
            io.out("  ${state.padEnd(10)} $what")
        }
        for (entry in packages) {
            io.checkCancelled()
            io.out("${entry.name} ${entry.version}-${entry.revision}")
            for (file in entry.files) {
                val state = when {
                    isIntact(file) -> "correcto"
                    node(file.path) == Node.Absent -> "falta"
                    else -> "modificado"
                }
                report(state, "~/${file.path}")
            }
            for ((command, target) in entry.commands.toSortedMap()) {
                val state = when (links.state(command)) {
                    CommandLinks.State.FOREIGN -> "ajeno"
                    CommandLinks.State.ABSENT -> "falta"
                    CommandLinks.State.OURS -> if (links.leadsTo(command, target)) "correcto" else "falta"
                }
                report(state, "comando $command")
            }
        }
        if (correct) Exit.OK else Exit.MODIFIED
    }

    private fun <T> exclusive(io: AurxIo, block: () -> T): T {
        if (!lock.tryLock()) fail("Hay otra operación de aurx en curso; espera a que termine")
        try {
            val notes = mutableListOf<String>()
            prepare(notes)
            notes.forEach(io::err)
            return block()
        } finally {
            lock.unlock()
        }
    }

    private fun prepare(notes: MutableList<String>) {
        home.mkdirs()
        transaction.recover(notes)
    }

    private fun planner(installed: Installed, name: String) =
        ConflictPlanner(paths, links, reservedCommands, systemPath, installed, name, stamp())

    private fun apply(id: String, name: String, plan: Plan, result: Installed, notes: MutableList<String>, io: AurxIo) {
        val journal = Journal(id, name, plan.steps, plan.commands, plan.removableFolders)
        transaction.run(journal, result, io::checkCancelled, notes)
        notes.addAll(0, plan.notes)
    }

    private fun confirm(files: List<String>, io: AurxIo) {
        io.err("Estos archivos tuyos son distintos de los del paquete:")
        files.forEach { io.err("  ~/$it") }
        if (!io.interactive) {
            throw AurxException(Exit.CONFLICT, "No se ha cambiado nada; repite con --backup para respaldarlos y reemplazarlos")
        }
        val answer = io.ask("¿Respaldarlos y reemplazarlos? [s/N] ").trim().lowercase(Locale.ROOT)
        if (answer !in setOf("s", "si", "sí")) throw AurxException(Exit.CONFLICT, "Cancelado; no se ha cambiado nada")
    }

    private fun node(path: String): Node? = try {
        nodeAt(paths.locate("~/$path"))
    } catch (_: HomePaths.Unreachable) {
        null
    }

    private fun isIntact(file: FileRecord) = node(file.path) == Node.Regular(file.sha256)

    private fun stamp() = clock().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss", Locale.ROOT))

    private fun fail(message: String): Nothing = throw AurxException(Exit.ERROR, message)
}
