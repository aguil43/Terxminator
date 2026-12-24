package dev.terxminator.session.local

import dev.terxminator.ssh.FileAccess.Companion.requireSafeName
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path

/**
 * El confinamiento a la carpeta personal [root]. Las rutas empiezan por `~`, como en la shell, y nunca
 * salen de ella: ni con `..`, ni siguiendo un enlace hacia el resto de los datos de la app.
 */
class HomePaths(val root: Path) {
    /** La ruta no se puede usar sin salir de la carpeta personal, o no lleva a ningún sitio. */
    class Unreachable(message: String) : IOException(message)

    /** Destino final de una ruta que existe, siguiendo enlaces. */
    fun real(path: String): Path {
        val target = unchecked(path).toRealPath()
        if (!target.startsWith(root.toRealPath())) throw outside(path)
        return target
    }

    /** El elemento en sí, sin seguirlo si es un enlace; puede no existir. */
    fun entry(path: String): Path = real(path.substringBeforeLast('/')).resolve(requireSafeName(path.substringAfterLast('/')))

    /**
     * Como [entry], pero tampoco hace falta que existan las carpetas intermedias: las que existan se siguen,
     * sin salir de la carpeta personal, y las que falten quedan tal cual.
     */
    fun locate(path: String): Path {
        if (!path.startsWith("$HOME/")) throw outside(path)
        val inside = root.toRealPath()
        val names = path.removePrefix("$HOME/").split('/')
        var folder = inside
        for (name in names.dropLast(1)) {
            val next = folder.resolve(requireSafeName(name))
            folder = if (!Files.exists(next, NOFOLLOW_LINKS)) {
                next
            } else {
                val real = try {
                    next.toRealPath()
                } catch (_: IOException) {
                    throw Unreachable("Enlace roto en el camino de $path")
                }
                if (!real.startsWith(inside)) throw outside(path)
                if (!Files.isDirectory(real)) throw Unreachable("Hace falta una carpeta en el camino de $path")
                real
            }
        }
        return folder.resolve(requireSafeName(names.last()))
    }

    fun unchecked(path: String): Path = when {
        path == HOME -> root
        path.startsWith("$HOME/") -> root.resolve(path.removePrefix("$HOME/"))
        else -> throw outside(path)
    }

    private fun outside(path: String) = Unreachable("Fuera de la carpeta personal: $path")

    companion object { const val HOME = "~" }
}
