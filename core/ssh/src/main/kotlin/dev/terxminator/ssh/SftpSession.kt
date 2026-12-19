package dev.terxminator.ssh

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import net.schmizz.sshj.sftp.FileMode
import net.schmizz.sshj.sftp.OpenMode
import net.schmizz.sshj.sftp.Response
import net.schmizz.sshj.sftp.SFTPClient
import net.schmizz.sshj.sftp.SFTPException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.EnumSet

enum class EntryType { FILE, DIRECTORY, SYMLINK, OTHER }

data class RemoteEntry(
    val path: String,
    val name: String,
    val type: EntryType,
    val size: Long,
    val modifiedEpochSeconds: Long,
)

/** Lado local de una subida. En Android lo implementa SAF; en los tests, java.io.File. */
interface LocalSource {
    val name: String
    val isDirectory: Boolean
    val size: Long
    fun children(): List<LocalSource>
    fun open(): InputStream
}

/** Directorio local de destino de una descarga. */
interface LocalDirectory {
    fun directory(name: String): LocalDirectory
    fun createFile(name: String): LocalFile
}

interface LocalFile {
    fun open(): OutputStream
    fun delete()
}

data class TransferProgress(val path: String, val fileBytes: Long, val fileSize: Long, val filesDone: Int)

data class TransferReport(val files: Int, val bytes: Long, val skipped: List<String>)

/** Qué hacer al subir un archivo que ya existe en el servidor. */
enum class OnConflict { FAIL, SKIP, OVERWRITE }

class SftpSession internal constructor(
    private val client: SFTPClient,
    private val io: CoroutineDispatcher,
) {
    suspend fun home(): String = sshCall(io) { client.canonicalize(".") }

    suspend fun resolve(path: String): String = sshCall(io) { client.canonicalize(path) }

    suspend fun list(path: String): List<RemoteEntry> = sshCall(io) {
        listBlocking(path).sortedWith(compareBy({ it.type != EntryType.DIRECTORY }, { it.name.lowercase() }))
    }

    /** Falla con [SshFailure.AlreadyExists] si el nombre está ocupado. */
    suspend fun createDirectory(dir: String, name: String): Unit = sshCall(io) {
        client.mkdir(freePath(dir, name))
    }

    /** Cambia el nombre dentro de la misma carpeta. Nunca reemplaza: [SshFailure.AlreadyExists]. */
    suspend fun rename(entry: RemoteEntry, name: String): Unit = sshCall(io) {
        client.rename(entry.path, freePath(entry.path.substringBeforeLast('/'), name))
    }

    /** Rutas que una subida de [source] a [remoteDir] encontraría ocupadas. No modifica nada. */
    suspend fun conflicts(source: LocalSource, remoteDir: String): List<String> = withContext(io) {
        buildList { findConflicts(source, remoteDir, this) }
    }

    /** Borra recursivamente. Los enlaces se eliminan sin seguirlos. */
    suspend fun delete(entry: RemoteEntry): Unit = withContext(io) {
        currentCoroutineContext().ensureActive()
        if (entry.type == EntryType.DIRECTORY) {
            sshCall(io) { listBlocking(entry.path) }.forEach { delete(it) }
            sshCall(io) { client.rmdir(entry.path) }
        } else {
            sshCall(io) { client.rm(entry.path) }
        }
    }

    /** Descarga un archivo o un árbol. [onProgress] se invoca en un hilo de E/S. */
    suspend fun download(
        entry: RemoteEntry,
        into: LocalDirectory,
        onProgress: (TransferProgress) -> Unit = {},
    ): TransferReport = withContext(io) {
        Tally(onProgress).also { downloadInto(entry, into, it) }.report()
    }

    /**
     * Sube un archivo o un árbol dentro de [remoteDir], fusionando los directorios existentes.
     * Al sobrescribir se escribe sobre el original, así que una transferencia interrumpida lo deja
     * incompleto. Un archivo nunca reemplaza a una carpeta ni al revés: se omite y consta en el informe.
     */
    suspend fun upload(
        source: LocalSource,
        remoteDir: String,
        onConflict: OnConflict = OnConflict.FAIL,
        onProgress: (TransferProgress) -> Unit = {},
    ): TransferReport = withContext(io) {
        Tally(onProgress).also { uploadInto(source, remoteDir, onConflict, it) }.report()
    }

    private suspend fun downloadInto(entry: RemoteEntry, into: LocalDirectory, tally: Tally) {
        currentCoroutineContext().ensureActive()
        when (entry.type) {
            EntryType.DIRECTORY -> {
                val target = into.directory(entry.name)
                sshCall(io) { listBlocking(entry.path) }.forEach { downloadInto(it, target, tally) }
            }
            EntryType.FILE -> downloadFile(entry, into, tally)
            EntryType.SYMLINK -> {
                // Seguir enlaces a directorios podría entrar en un ciclo: solo se siguen a archivos.
                val attrs = sshCall(io) { client.statExistence(entry.path) }
                if (attrs?.type == FileMode.Type.REGULAR) {
                    downloadFile(entry.copy(size = attrs.size), into, tally)
                } else {
                    tally.skipped += entry.path
                }
            }
            EntryType.OTHER -> tally.skipped += entry.path
        }
    }

    private suspend fun downloadFile(entry: RemoteEntry, into: LocalDirectory, tally: Tally) {
        val target = into.createFile(entry.name)
        try {
            client.open(entry.path).use { remote ->
                remote.ReadAheadRemoteFileInputStream(MAX_IN_FLIGHT).use { input ->
                    target.open().use { output -> copy(input, output, entry.path, entry.size, tally) }
                }
            }
        } catch (t: Throwable) {
            runCatching { target.delete() }
            throw t
        }
    }

    private suspend fun uploadInto(source: LocalSource, remoteDir: String, onConflict: OnConflict, tally: Tally) {
        currentCoroutineContext().ensureActive()
        val path = join(remoteDir, requireSafeName(source.name))
        val existing = sshCall(io) { client.statExistence(path) }
        val sameKind = existing == null || (existing.type == FileMode.Type.DIRECTORY) == source.isDirectory
        if (!sameKind || (existing != null && !source.isDirectory && onConflict != OnConflict.OVERWRITE)) {
            if (onConflict == OnConflict.FAIL) throw SshFailure.AlreadyExists(path)
            tally.skipped += path
            return
        }
        if (source.isDirectory) {
            if (existing == null) sshCall(io) { client.mkdir(path) }
            source.children().forEach { uploadInto(it, path, onConflict, tally) }
            return
        }

        val modes = EnumSet.of(OpenMode.WRITE, OpenMode.CREAT)
        modes += if (existing == null) OpenMode.EXCL else OpenMode.TRUNC
        source.open().use { input ->
            val remote = client.open(path, modes)
            try {
                remote.use {
                    val output = it.RemoteFileOutputStream(0, MAX_IN_FLIGHT)
                    copy(input, output, path, source.size, tally)
                    output.flush() // espera las confirmaciones pendientes del servidor
                }
            } catch (t: Throwable) {
                if (existing == null) runCatching { client.rm(path) }
                throw t
            }
        }
    }

    private suspend fun findConflicts(source: LocalSource, remoteDir: String, found: MutableList<String>) {
        currentCoroutineContext().ensureActive()
        val path = join(remoteDir, requireSafeName(source.name))
        val existing = sshCall(io) { client.statExistence(path) } ?: return
        if (source.isDirectory && existing.type == FileMode.Type.DIRECTORY) {
            source.children().forEach { findConflicts(it, path, found) }
        } else {
            found += path
        }
    }

    /** Ruta de [name] en [dir], comprobando que no la ocupa nada, ni siquiera un enlace roto. */
    private fun freePath(dir: String, name: String): String {
        val path = join(dir, requireSafeName(name))
        try {
            client.lstat(path)
        } catch (e: SFTPException) {
            if (e.statusCode == Response.StatusCode.NO_SUCH_FILE) return path
            throw e
        }
        throw SshFailure.AlreadyExists(path)
    }

    private suspend fun copy(input: InputStream, output: OutputStream, path: String, size: Long, tally: Tally) {
        val buffer = ByteArray(CHUNK_SIZE)
        var done = 0L
        while (true) {
            currentCoroutineContext().ensureActive()
            val read = input.read(buffer)
            if (read < 0) break
            output.write(buffer, 0, read)
            done += read
            tally.bytes += read
            tally.onProgress(TransferProgress(path, done, size, tally.files))
        }
        tally.files++
    }

    private fun listBlocking(path: String): List<RemoteEntry> =
        client.ls(path).filter { it.name != "." && it.name != ".." }.map {
            RemoteEntry(
                path = join(path, requireSafeName(it.name)),
                name = it.name,
                type = when (it.attributes.type) {
                    FileMode.Type.DIRECTORY -> EntryType.DIRECTORY
                    FileMode.Type.REGULAR -> EntryType.FILE
                    FileMode.Type.SYMLINK -> EntryType.SYMLINK
                    else -> EntryType.OTHER
                },
                size = it.attributes.size,
                modifiedEpochSeconds = it.attributes.mtime,
            )
        }

    private class Tally(val onProgress: (TransferProgress) -> Unit) {
        var files = 0
        var bytes = 0L
        val skipped = mutableListOf<String>()
        fun report() = TransferReport(files, bytes, skipped.toList())
    }

    companion object {
        private const val CHUNK_SIZE = 32 * 1024
        private const val MAX_IN_FLIGHT = 16

        fun join(dir: String, name: String): String = if (dir.endsWith("/")) dir + name else "$dir/$name"

        /** Un servidor malicioso podría anunciar `../../x` para escribir fuera del destino. */
        internal fun requireSafeName(name: String): String {
            if (name.isEmpty() || name == "." || name == ".." || '/' in name || '\u0000' in name) {
                throw IOException("Nombre de archivo no válido: $name")
            }
            return name
        }
    }
}
