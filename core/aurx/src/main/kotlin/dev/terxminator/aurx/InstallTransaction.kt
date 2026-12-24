package dev.terxminator.aurx

import dev.terxminator.session.local.HomePaths
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.util.Locale

/**
 * MKDIR crea la carpeta `~/path`. TAKE aparta `~/path` y PUT trae algo a `~/path`; el otro extremo es
 * [staged] (dentro de staging) o [backup] (dentro de `~`). [sha256] es el del archivo que se mueve.
 */
internal enum class Op { MKDIR, TAKE, PUT }

internal data class Step(
    val op: Op,
    val path: String,
    val sha256: String? = null,
    val staged: String? = null,
    val backup: String? = null,
)

/** El plan completo de un cambio, que se escribe antes de empezarlo. */
internal class Journal(
    val id: String,
    val packageName: String,
    val steps: List<Step>,
    val commands: List<String>,
    val removableFolders: List<String>,
)

private val STAGED = Regex("(new|old)/[0-9]{1,5}")

/**
 * Aplica un plan o no aplica nada. El punto de confirmación es el renombrado de installed.json con el id
 * de la transacción: antes, todo se deshace; después, solo queda limpiar. Ningún archivo se borra antes de
 * confirmar, y deshacer y limpiar se pueden interrumpir y repetir.
 */
internal class InstallTransaction(
    private val home: HomePaths,
    private val state: File,
    private val store: InstalledStore,
    private val links: CommandLinks,
    /** Marca de tiempo para las carpetas de respaldo. */
    private val stamp: () -> String,
    private val checkpoint: () -> Unit,
) {
    private val journalFile = File(state, "transaction.json")

    fun staging(id: String) = File(state, "staging/$id")

    /**
     * Ejecuta [journal] y deja [result] como lo instalado. Si falla o se cancela antes de confirmar, deshace y
     * relanza; en [notes] queda lo que haya que contar, también entonces.
     */
    fun run(journal: Journal, result: Installed, checkCancelled: () -> Unit, notes: MutableList<String>) {
        checkCancelled()
        checkpoint()
        write(journal)
        try {
            for (step in journal.steps) {
                checkCancelled()
                checkpoint()
                apply(journal, step)
            }
            journal.steps.filter { it.op != Op.MKDIR }.mapNotNullTo(HashSet()) { inHome(it.path)?.parent }.forEach(::syncFolder)
            checkCancelled()
            checkpoint()
            store.write(result.copy(transaction = journal.id))
        } catch (e: Exception) {
            val committed = try {
                (store.read().transaction == journal.id).also { if (!it) rollback(journal, notes) }
            } catch (undo: Exception) {
                e.addSuppressed(undo)
                throw AurxException(
                    Exit.ERROR,
                    "${e.message}. Además no se pudo deshacer todavía (${undo.message}); se reintentará.",
                )
            }
            if (!committed) throw e
        }
        try {
            finish(journal, notes)
        } catch (e: IOException) {
            notes += "El cambio está hecho, pero no se pudo terminar la limpieza (${e.message}); se reintentará."
        }
    }

    /** Lo que dejó a medias un proceso que murió. */
    fun recover(notes: MutableList<String>) {
        val journal = read()
        if (journal == null) {
            deleteTree(File(state, "staging"))
            return
        }
        if (store.read().transaction == journal.id) finish(journal, notes) else rollback(journal, notes)
    }

    private fun apply(journal: Journal, step: Step) {
        val target = home.locate("~/${step.path}")
        fun changed(): Nothing = throw AurxException(Exit.CONFLICT, "~/${step.path} cambió mientras se trabajaba")
        when (step.op) {
            Op.MKDIR -> if (!isFolder(target)) {
                if (exists(target)) changed()
                Files.createDirectory(target)
            }
            Op.TAKE -> {
                val other = other(journal, step)
                if (nodeAt(target) != Node.Regular(step.sha256!!) || exists(other)) changed()
                Files.createDirectories(other.parent)
                move(target, other)
            }
            Op.PUT -> {
                val other = other(journal, step)
                if (exists(target) || nodeAt(other) != Node.Regular(step.sha256!!)) changed()
                move(other, target)
            }
        }
    }

    private fun rollback(journal: Journal, notes: MutableList<String>) {
        for (step in journal.steps.asReversed()) {
            checkpoint()
            undo(journal, step, notes)
        }
        close(journal)
    }

    private fun undo(journal: Journal, step: Step, notes: MutableList<String>) {
        val target = inHome(step.path)
        if (step.op == Op.MKDIR) {
            if (target != null && isEmptyFolder(target)) Files.delete(target)
            return
        }
        val other = if (step.staged != null) other(journal, step) else inHome(step.backup!!) ?: return
        if (step.op == Op.PUT) {
            // Si sigue en su origen, no se llegó a mover o ya se devolvió.
            if (exists(other) || target == null || !exists(target)) return
            if (nodeAt(target) == Node.Regular(step.sha256!!)) {
                Files.createDirectories(other.parent)
                move(target, other)
            } else {
                notes += "Se conserva ~/${step.path}, que cambió entretanto."
            }
        } else {
            if (!exists(other)) return
            if (target != null && !exists(target)) {
                Files.createDirectories(target.parent)
                move(other, target)
            } else if (step.backup != null) {
                notes += "Tu ~/${step.path} anterior está en ~/${step.backup}"
            } else if (nodeAt(other) != Node.Regular(step.sha256!!)) {
                rescue(journal, step.path, other, notes)
            }
        }
    }

    private fun finish(journal: Journal, notes: MutableList<String>) {
        for (step in journal.steps) {
            if (step.op != Op.TAKE || step.staged == null) continue
            val old = other(journal, step)
            // Lo cambiaron justo al apartarlo, o siguen escribiendo en él: no se borra.
            if (exists(old) && nodeAt(old) != Node.Regular(step.sha256!!)) {
                checkpoint()
                rescue(journal, step.path, old, notes)
            }
        }
        journal.removableFolders.sortedByDescending { it.count { c -> c == '/' } }.forEach(::removeIfEmpty)
        for (step in journal.steps) {
            if (step.op != Op.PUT) continue
            var folder = step.backup?.substringBeforeLast('/') ?: continue
            while (folder == STATE_IN_HOME || folder.startsWith("$STATE_IN_HOME/")) {
                removeIfEmpty(folder)
                folder = folder.substringBeforeLast('/')
            }
        }
        val commands = store.read().find(journal.packageName)?.commands.orEmpty()
        journal.commands.forEach { name -> links.trySync(name, commands[name])?.let { notes += it } }
        close(journal)
    }

    /** Primero el diario: sin él, lo que quede en staging ya no hace falta. */
    private fun close(journal: Journal) {
        checkpoint()
        Files.delete(journalFile.toPath())
        checkpoint()
        deleteTree(staging(journal.id))
    }

    /** Si no se puede, se queda: una carpeta vacía no justifica dejar el cambio a medias. */
    private fun removeIfEmpty(path: String) {
        val folder = inHome(path) ?: return
        if (!isEmptyFolder(folder)) return
        checkpoint()
        try {
            Files.delete(folder)
        } catch (e: IOException) {
            // sin permiso, por ejemplo
        }
    }

    /** Guarda en los respaldos un archivo de staging que no se puede devolver ni borrar. */
    private fun rescue(journal: Journal, path: String, file: Path, notes: MutableList<String>) {
        val time = stamp()
        val base = generateSequence(1) { it + 1 }
            .map { "$BACKUPS/${journal.packageName}/$time" + if (it == 1) "" else "-$it" }
            .first { !exists(home.locate("~/$it")) }
        val target = home.locate("~/$base/$path")
        Files.createDirectories(target.parent)
        move(file, target)
        notes += "Se guardó una copia cambiada de ~/$path en ~/$base/$path"
    }

    /** Null si ya no se puede llegar sin salir de `~`: ahí no se toca nada. */
    private fun inHome(path: String): Path? = try {
        home.locate("~/$path")
    } catch (_: HomePaths.Unreachable) {
        null
    }

    private fun other(journal: Journal, step: Step): Path =
        if (step.staged != null) File(staging(journal.id), step.staged).toPath() else home.locate("~/${step.backup}")

    private fun write(journal: Journal) {
        val steps = journal.steps.map {
            JSONObject().put("op", it.op.name.lowercase(Locale.ROOT)).put("path", it.path)
                .putOpt("sha256", it.sha256).putOpt("staged", it.staged).putOpt("backup", it.backup)
        }
        val root = JSONObject().put("schema", 1).put("id", journal.id).put("package", journal.packageName)
            .put("steps", JSONArray(steps)).put("commands", JSONArray(journal.commands))
            .put("remove_folders", JSONArray(journal.removableFolders))
        writeAtomically(journalFile, root.toString())
    }

    private fun read(): Journal? {
        if (!journalFile.exists()) return null
        return readStrict(journalFile) { root ->
            val steps = root.objects("steps").map { fields ->
                val op = Op.entries.find { it.name.lowercase(Locale.ROOT) == fields.text("op", 8) } ?: fields.wrong("op")
                val staged = if (fields.has("staged")) fields.text("staged", 16) else null
                val backup = if (fields.has("backup")) fields.path("backup") else null
                if (staged != null && !STAGED.matches(staged)) fields.wrong("staged")
                if (backup != null && !backup.startsWith("$BACKUPS/")) fields.wrong("backup")
                if (op != Op.MKDIR && (staged == null) == (backup == null)) fields.wrong("staged")
                Step(op, fields.path("path"), if (op == Op.MKDIR) null else fields.sha("sha256"), staged, backup)
            }
            fun strings(key: String, valid: (String) -> Boolean): List<String> {
                val list = root.required(key) as? JSONArray ?: root.wrong(key)
                return (0 until list.length()).map { (list.opt(it) as? String)?.takeIf(valid) ?: root.wrong(key) }
            }
            val id = root.text("id", 64)
            if (!Rules.isName(id)) root.wrong("id")
            Journal(
                id, root.name("package"), steps, strings("commands", Rules::isName),
                strings("remove_folders", Rules::isRelativePath),
            )
        }
    }
}
