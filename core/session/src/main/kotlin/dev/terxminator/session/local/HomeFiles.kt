package dev.terxminator.session.local

import dev.terxminator.ssh.EntryType
import dev.terxminator.ssh.FileAccess
import dev.terxminator.ssh.RemoteEntry
import dev.terxminator.ssh.SshFailure
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.AccessDeniedException
import java.nio.file.DirectoryNotEmptyException
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.BasicFileAttributes

/**
 * La carpeta personal de la shell local. Las rutas empiezan por `~`, como en la shell, y nunca salen de
 * ella: ni con `..`, ni siguiendo un enlace hacia el resto de los datos de la app.
 */
class HomeFiles(home: File, io: CoroutineDispatcher = Dispatchers.IO) : FileAccess(io) {
    private val root: Path = home.toPath()

    /** La shell puede haberla borrado. */
    override suspend fun home(): String = call {
        Files.createDirectories(root)
        HOME
    }

    /** Si la shell ha borrado la carpeta, la más cercana que siga existiendo. */
    override suspend fun resolve(path: String): String = call {
        Files.createDirectories(root)
        var nearest = path
        while (nearest != HOME && !Files.exists(unchecked(nearest))) nearest = nearest.substringBeforeLast('/')
        val inside = root.toRealPath().relativize(real(nearest)).toString()
        if (inside.isEmpty()) HOME else join(HOME, inside)
    }

    /**
     * Un archivo o carpeta para mostrarlo fuera de la app, o null si no se puede. Un enlace a un archivo de
     * aquí se ve como ese archivo; los enlaces a carpetas no se muestran, porque pueden formar ciclos.
     */
    suspend fun document(path: String): RemoteEntry? = call {
        val item = if (path == HOME) real(path) else entry(path)
        if (!Files.exists(item, NOFOLLOW_LINKS)) return@call null
        val isLink = Files.isSymbolicLink(item)
        val target = try {
            real(path)
        } catch (_: IOException) {
            return@call null
        }
        val attributes = Files.readAttributes(target, BasicFileAttributes::class.java)
        val type = attributes.type()
        if (type != EntryType.FILE && (isLink || type != EntryType.DIRECTORY)) return@call null
        RemoteEntry(path, path.substringAfterLast('/'), type, attributes.size(), attributes.lastModifiedTime().toMillis() / 1000)
    }

    /** El archivo de verdad, siguiendo enlaces, si está dentro de la carpeta personal. */
    suspend fun locate(path: String): File = call { real(path).toFile() }

    /** Crea un archivo o carpeta vacíos. Si el nombre está ocupado usa «nombre (1).ext». Devuelve la ruta. */
    suspend fun createFree(dir: String, name: String, directory: Boolean): String = call {
        requireSafeName(name)
        val dot = if (directory) -1 else name.lastIndexOf('.')
        val (base, extension) = if (dot > 0) name.substring(0, dot) to name.substring(dot) else name to ""
        generateSequence(0) { it + 1 }.firstNotNullOf { number ->
            val path = join(dir, if (number == 0) name else "$base ($number)$extension")
            try {
                if (directory) Files.createDirectory(entry(path)) else Files.createFile(entry(path))
                path
            } catch (_: FileAlreadyExistsException) {
                null
            }
        }
    }

    override suspend fun <T> call(block: () -> T): T = withContext(io) { explaining { block() } }

    override fun entries(path: String): List<RemoteEntry> = Files.newDirectoryStream(real(path)).use { children ->
        children.mapNotNull { child ->
            val attributes = try {
                Files.readAttributes(child, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
            } catch (_: NoSuchFileException) {
                return@mapNotNull null // la shell lo acaba de borrar
            }
            val name = child.fileName.toString()
            RemoteEntry(join(path, name), name, attributes.type(), attributes.size(), attributes.lastModifiedTime().toMillis() / 1000)
        }
    }

    override fun stat(path: String): Stat? {
        val entry = entry(path)
        if (!Files.exists(entry, NOFOLLOW_LINKS)) return null
        val target = try {
            real(path)
        } catch (_: IOException) {
            return Stat(EntryType.OTHER, 0) // enlace roto o hacia fuera: ocupa el nombre, pero no se sigue
        }
        val attributes = Files.readAttributes(target, BasicFileAttributes::class.java)
        return Stat(attributes.type(), attributes.size())
    }

    override fun isTaken(path: String) = Files.exists(entry(path), NOFOLLOW_LINKS)
    override fun makeDirectory(path: String) { Files.createDirectory(entry(path)) }
    override fun move(from: String, to: String) { Files.move(entry(from), entry(to)) }
    override fun removeDirectory(path: String) = Files.delete(entry(path))
    override fun removeFile(path: String) = Files.delete(entry(path))

    override suspend fun read(path: String, use: suspend (InputStream) -> Unit) =
        explaining { Files.newInputStream(real(path)).use { use(it) } }

    override suspend fun write(path: String, isNew: Boolean, use: suspend (OutputStream) -> Unit) = explaining {
        val target = if (isNew) entry(path) else real(path)
        val mode = if (isNew) StandardOpenOption.CREATE_NEW else StandardOpenOption.TRUNCATE_EXISTING
        val output = Files.newOutputStream(target, StandardOpenOption.WRITE, mode)
        try {
            output.use { use(it) }
        } catch (t: Throwable) {
            if (isNew) runCatching { Files.delete(target) }
            throw t
        }
    }

    /** Destino final de una ruta que existe, siguiendo enlaces. */
    private fun real(path: String): Path {
        val target = unchecked(path).toRealPath()
        if (!target.startsWith(root.toRealPath())) throw IOException("Fuera de la carpeta personal: $path")
        return target
    }

    /** El elemento en sí, sin seguirlo si es un enlace; puede no existir. */
    private fun entry(path: String): Path = real(path.substringBeforeLast('/')).resolve(requireSafeName(path.substringAfterLast('/')))

    private fun unchecked(path: String): Path = when {
        path == HOME -> root
        path.startsWith("$HOME/") -> root.resolve(path.removePrefix("$HOME/"))
        else -> throw IOException("Fuera de la carpeta personal: $path")
    }

    /** El mensaje de estas excepciones es solo la ruta, y completa. */
    private inline fun <T> explaining(block: () -> T): T = try {
        block()
    } catch (e: FileAlreadyExistsException) {
        throw SshFailure.AlreadyExists(shown(e.file))
    } catch (e: NoSuchFileException) {
        throw IOException("No existe: ${shown(e.file)}", e)
    } catch (e: AccessDeniedException) {
        throw IOException("Sin permiso: ${shown(e.file)}", e)
    } catch (e: DirectoryNotEmptyException) {
        throw IOException("La carpeta no está vacía: ${shown(e.file)}", e)
    }

    private fun shown(path: String?): String {
        val text = path.orEmpty()
        val base = listOf(root.toString(), runCatching { root.toRealPath().toString() }.getOrDefault(root.toString()))
        return base.firstOrNull { text.startsWith(it) }?.let { HOME + text.removePrefix(it) } ?: text
    }

    private fun BasicFileAttributes.type() = when {
        isDirectory -> EntryType.DIRECTORY
        isRegularFile -> EntryType.FILE
        isSymbolicLink -> EntryType.SYMLINK
        else -> EntryType.OTHER
    }

    companion object { const val HOME = "~" }
}
