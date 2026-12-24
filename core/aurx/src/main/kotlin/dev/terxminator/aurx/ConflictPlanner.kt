package dev.terxminator.aurx

import dev.terxminator.session.local.HomePaths
import java.io.File
import java.nio.file.Files
import java.nio.file.Path

/**
 * Lo que habría que hacer en `~`, calculado sin tocar nada. Con [blockers] no se puede hacer; [confirm] son
 * archivos del usuario que solo se respaldan y reemplazan si lo acepta.
 */
internal class Plan(
    val blockers: List<String>,
    val confirm: List<String>,
    val steps: List<Step>,
    /** Cómo quedará registrado el paquete; null si se desinstala. */
    val record: InstalledPackage?,
    /** Comandos cuyos enlaces pueden cambiar. */
    val commands: List<String>,
    /** Carpetas que borrar si quedan vacías. */
    val removableFolders: List<String>,
    /** Lo que hay que contar si se lleva a cabo. */
    val notes: List<String>,
)

/** Decide qué pasos hacen falta para instalar, actualizar, reparar o desinstalar. */
internal class ConflictPlanner(
    private val home: HomePaths,
    private val links: CommandLinks,
    /** Nombres de los programas de la app. */
    private val reserved: Set<String>,
    /** Las carpetas de programas de Android. */
    private val systemPath: List<File>,
    private val installed: Installed,
    private val name: String,
    private val stamp: String,
) {
    private val blockers = mutableListOf<String>()
    private val confirm = mutableListOf<String>()
    private val folders = LinkedHashSet<String>()
    private val fileFolders = LinkedHashSet<String>()
    private val moves = mutableListOf<Step>()
    private val notes = mutableListOf<String>()
    private var staged = 0
    private val backupBase by lazy {
        generateSequence(1) { it + 1 }
            .map { "$BACKUPS/$name/$stamp" + if (it == 1) "" else "-$it" }
            .first { base -> node(base).let { it == null || it == Node.Absent } } // null: lo dirá backUp
    }

    fun install(entry: PackageEntry, repository: String, payloads: List<Payload>, now: String): Plan {
        val old = installed.find(name)
        val previous = old?.files.orEmpty().associateBy { it.path }
        val others = installed.packages.filter { it.name != name }
            .flatMap { owner -> owner.files.map { where(it.path) to owner.name } }.toMap()
        val seen = HashSet<Any>()
        val records = payloads.mapNotNull { payload ->
            val target = where(payload.path)
            val owner = others[target]
            val real = (target as? Path)?.let { home.root.toRealPath().relativize(it).toString() }
            when {
                owner != null -> block("~/${payload.path} es del paquete $owner")
                real != null && Rules.isReserved(real) -> block("~/${payload.path} lleva a un sitio reservado (~/$real)")
                !seen.add(target) -> block("~/${payload.path} y otro archivo del paquete son el mismo por un enlace")
                else -> place(payload, previous[payload.path])
            }
        }
        val kept = payloads.mapTo(HashSet()) { it.path }
        old?.files.orEmpty().filter { it.path !in kept }.forEach(::discard)
        entry.commands.keys.sorted().forEach(::checkCommand)

        val needed = payloads.flatMapTo(HashSet()) { ancestors(it.path) }
        val (stay, leave) = old?.directories.orEmpty().partition { it in needed }
        val record = InstalledPackage(
            name, entry.version, entry.revision, entry.type, entry.license, repository, entry.archive.sha256, now,
            records, (stay + fileFolders).distinct(), entry.commands,
        )
        return plan(record, (old?.commands?.keys.orEmpty() + entry.commands.keys), leave)
    }

    fun remove(): Plan {
        val old = checkNotNull(installed.find(name))
        old.files.forEach(::discard)
        return plan(null, old.commands.keys, old.directories)
    }

    private fun plan(record: InstalledPackage?, commands: Set<String>, removable: List<String>) = Plan(
        blockers, confirm, folders.map { Step(Op.MKDIR, it) } + moves, record, commands.sorted(), removable, notes,
    )

    /** Dónde está de verdad [path], o la propia ruta si no se puede llegar (ya lo dirá [node]). */
    private fun where(path: String): Any = try {
        home.locate("~/$path")
    } catch (_: HomePaths.Unreachable) {
        path
    }

    /** Null si no se puede llegar. */
    private fun node(path: String): Node? = try {
        nodeAt(home.locate("~/$path"))
    } catch (_: HomePaths.Unreachable) {
        null
    }

    private fun block(message: String): Nothing? {
        blockers += message
        return null
    }

    private fun place(payload: Payload, old: FileRecord?): FileRecord? {
        val path = payload.path
        fun record(origin: Origin, backup: String? = null) = FileRecord(path, payload.sha256, payload.size, origin, backup)
        fun put() {
            require(path)
            moves += Step(Op.PUT, path, payload.sha256, staged = payload.staged)
        }
        return when (val current = node(path)) {
            null -> block("~/$path: un archivo ocupa el sitio de una carpeta, o un enlace lleva fuera de ~")
            Node.Other -> block("~/$path es una carpeta, un enlace u otra cosa que no es un archivo")
            Node.Absent -> {
                put()
                if (old?.origin == Origin.REPLACED) record(Origin.REPLACED, old.backup) else record(Origin.CREATED)
            }
            is Node.Regular -> when {
                current.sha256 == payload.sha256 ->
                    if (old == null) record(Origin.EXISTING) else record(old.origin, old.backup)
                old != null && current.sha256 == old.sha256 && old.origin != Origin.EXISTING -> {
                    takeAway(path, current.sha256)
                    put()
                    record(old.origin, old.backup)
                }
                else -> {
                    confirm += path
                    val backup = backUp(path, current.sha256)
                    put()
                    when (old?.origin) {
                        Origin.CREATED -> record(Origin.CREATED)
                        // El respaldo que se restaurará es el primero; este queda además.
                        Origin.REPLACED -> record(Origin.REPLACED, old.backup)
                        else -> record(Origin.REPLACED, backup)
                    }
                }
            }
        }
    }

    /** Un archivo que deja de ser del paquete, porque se desinstala o la versión nueva no lo trae. */
    private fun discard(record: FileRecord) {
        if (record.origin == Origin.EXISTING) return
        val path = record.path
        when (val current = node(path)) {
            null -> {
                notes += "No se toca ~/$path: ya no se puede llegar sin salir de ~."
                record.backup?.let { notes += "  Tu archivo original está en ~/$it" }
            }
            Node.Absent -> restore(record)
            is Node.Regular -> if (current.sha256 == record.sha256) {
                takeAway(path, current.sha256)
                restore(record)
            } else {
                keep(record)
            }
            Node.Other -> keep(record)
        }
    }

    private fun keep(record: FileRecord) {
        notes += "Se conserva ~/${record.path} porque lo has cambiado."
        record.backup?.let { notes += "  Tu archivo original está en ~/$it" }
    }

    private fun restore(record: FileRecord) {
        val backup = record.backup ?: return
        val current = node(backup)
        if (current !is Node.Regular) {
            notes += "No se puede restaurar ~/${record.path}: falta su respaldo ~/$backup"
            return
        }
        ancestors(record.path).filter { node(it) == Node.Absent }.forEach { folders += it }
        moves += Step(Op.PUT, record.path, current.sha256, backup = backup)
        notes += "Se restaura tu ~/${record.path}"
    }

    /** Apunta las carpetas que faltan para [path]; las de archivos del paquete se registran. */
    private fun require(path: String) = ancestors(path).filter { node(it) == Node.Absent }.forEach {
        folders += it
        fileFolders += it
    }

    /** Aparta un archivo que puso aurx y nadie ha cambiado; se borra al confirmar. */
    private fun takeAway(path: String, sha256: String) {
        moves += Step(Op.TAKE, path, sha256, staged = "old/${staged++}")
    }

    private fun backUp(path: String, sha256: String): String? {
        val backup = "$backupBase/$path"
        if (node(backup) == null) return block("No se puede respaldar en ~/$backup")
        ancestors(backup).filter { node(it) == Node.Absent }.forEach { folders += it }
        moves += Step(Op.TAKE, path, sha256, backup = backup)
        notes += "Tu ~/$path está respaldado en ~/$backup"
        return backup
    }

    private fun checkCommand(command: String) {
        val owner = installed.packages.find { it.name != name && command in it.commands }
        when {
            command in reserved -> block("El comando $command es de la app")
            owner != null -> block("El comando $command es del paquete ${owner.name}")
            links.state(command) == CommandLinks.State.FOREIGN ->
                block("El comando $command: ya hay algo tuyo en ~/.local/bin/$command")
            systemPath.any { File(it, command).let { file -> file.isFile && Files.isExecutable(file.toPath()) } } ->
                block("El comando $command: Android ya tiene un programa con ese nombre")
        }
    }

    private fun ancestors(path: String): List<String> {
        val parts = path.split('/')
        return (1 until parts.size).map { parts.take(it).joinToString("/") }
    }
}
