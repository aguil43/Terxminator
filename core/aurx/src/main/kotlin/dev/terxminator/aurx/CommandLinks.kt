package dev.terxminator.aurx

import dev.terxminator.session.local.HomePaths
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path

private const val CLIENT = "libaurx.so"

/**
 * Los dos enlaces de cada comando de un paquete: `[folder]/<nombre>` lleva a su script en `~`, y
 * `~/.local/bin/<nombre>` al cliente ([client]), que abre ese script con la shell (ver aurx.c). El segundo
 * es nuestro solo si es un enlace a un libaurx.so; lo demás que haya con ese nombre no se toca.
 */
internal class CommandLinks(
    private val home: HomePaths,
    private val folder: File,
    private val client: () -> File,
    private val checkpoint: () -> Unit,
) {
    enum class State { ABSENT, OURS, FOREIGN }

    fun state(name: String): State {
        val link = try {
            bin(name)
        } catch (_: HomePaths.Unreachable) {
            return State.FOREIGN
        }
        return when {
            !exists(link) -> State.ABSENT
            Files.isSymbolicLink(link) && Files.readSymbolicLink(link).fileName?.toString() == CLIENT -> State.OURS
            else -> State.FOREIGN
        }
    }

    /** Si el enlace de `commands/` lleva a `~/[target]`. */
    fun leadsTo(name: String, target: String): Boolean {
        val link = File(folder, name).toPath()
        return Files.isSymbolicLink(link) && Files.readSymbolicLink(link) == script(target)
    }

    /** Los comandos con enlace en `commands/`, instalados o no. */
    fun names(): List<String> = folder.list().orEmpty().filter(Rules::isName)

    /**
     * Deja los enlaces de [name] como corresponde a [target], o sin ellos si es null. Devuelve un aviso. El de
     * `commands/` va después: mientras quede, se sabe que hay algo que quitar (ver [names]).
     */
    fun sync(name: String, target: String?): String? {
        val warning = syncBin(name, target != null)
        val inner = File(folder, name).toPath()
        if (target == null || !leadsTo(name, target)) {
            checkpoint()
            Files.deleteIfExists(inner)
            if (target != null) {
                folder.mkdirs()
                checkpoint()
                Files.createSymbolicLink(inner, script(target))
            }
        }
        return warning
    }

    /** Como [sync], pero un fallo también es un aviso: los enlaces se rehacen al abrir cada shell. */
    fun trySync(name: String, target: String?): String? = try {
        sync(name, target)
    } catch (e: IOException) {
        "No se pudo enlazar el comando $name: ${e.message}"
    }

    private fun syncBin(name: String, wanted: Boolean): String? {
        when (state(name)) {
            State.FOREIGN ->
                return if (wanted) "No se ha enlazado el comando $name: ~/.local/bin/$name ya está ocupado." else null
            State.OURS -> {
                val link = bin(name)
                if (wanted && Files.readSymbolicLink(link) == client().toPath()) return null
                checkpoint()
                Files.delete(link)
            }
            State.ABSENT -> Unit
        }
        if (wanted) {
            val link = bin(name)
            checkpoint()
            link.parent?.let { Files.createDirectories(it) }
            Files.createSymbolicLink(link, client().toPath())
        }
        return null
    }

    private fun bin(name: String) = home.locate("~/.local/bin/$name")

    private fun script(target: String): Path = home.root.resolve(target)
}
