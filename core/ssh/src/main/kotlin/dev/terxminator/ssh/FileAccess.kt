package dev.terxminator.ssh

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

enum class EntryType { FILE, DIRECTORY, SYMLINK, OTHER }

data class RemoteEntry(
    val path: String,
    val name: String,
    val type: EntryType,
    val size: Long,
    val modifiedEpochSeconds: Long,
)

/** Origen de una subida. En Android lo implementa SAF; en los tests, java.io.File. */
interface LocalSource {
    val name: String
    val isDirectory: Boolean
    val size: Long
    fun children(): List<LocalSource>
    fun open(): InputStream
}

/** Directorio de destino de una descarga. */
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

/** Qué hacer al subir un archivo que ya existe en el destino. */
enum class OnConflict { FAIL, SKIP, OVERWRITE }

/**
 * Archivos a los que da acceso una sesión. Aquí están los recorridos y las reglas (conflictos, nombres
 * seguros, enlaces); cada origen aporta las operaciones básicas, que pueden bloquear el hilo.
 */
abstract class FileAccess(protected val io: CoroutineDispatcher) {
    abstract suspend fun home(): String

    /** Ruta sin `..` ni enlaces. */
    abstract suspend fun resolve(path: String): String

    protected class Stat(val type: EntryType, val size: Long)

    /** Ejecuta [block] en [io] y normaliza sus errores. */
    protected abstract suspend fun <T> call(block: () -> T): T
    protected abstract fun entries(path: String): List<RemoteEntry>

    /** Sigue los enlaces. null si no existe. */
    protected abstract fun stat(path: String): Stat?

    /** Si algo ocupa la ruta, aunque sea un enlace roto. */
    protected abstract fun isTaken(path: String): Boolean
    protected abstract fun makeDirectory(path: String)
    protected abstract fun move(from: String, to: String)
    protected abstract fun removeDirectory(path: String)

    /** Si es un enlace, quita el enlace. */
    protected abstract fun removeFile(path: String)
    protected abstract suspend fun read(path: String, use: suspend (InputStream) -> Unit)

    /** [isNew]: crea el archivo, y falla si ya existe; si no, lo sobrescribe. */
    protected abstract suspend fun write(path: String, isNew: Boolean, use: suspend (OutputStream) -> Unit)

    suspend fun list(path: String): List<RemoteEntry> = call {
        entries(path).sortedWith(compareBy({ it.type != EntryType.DIRECTORY }, { it.name.lowercase() }))
    }

    /** Falla con [SshFailure.AlreadyExists] si el nombre está ocupado. */
    suspend fun createDirectory(dir: String, name: String): Unit = call { makeDirectory(freePath(dir, name)) }

    /** Cambia el nombre dentro de la misma carpeta. Nunca reemplaza: [SshFailure.AlreadyExists]. */
    suspend fun rename(entry: RemoteEntry, name: String): Unit = call {
        move(entry.path, freePath(entry.path.substringBeforeLast('/'), name))
    }

    /** Rutas que una subida de [source] a [remoteDir] encontraría ocupadas. No modifica nada. */
    suspend fun conflicts(source: LocalSource, remoteDir: String): List<String> = withContext(io) {
        buildList { findConflicts(source, remoteDir, this) }
    }

    /** Borra recursivamente. Los enlaces se eliminan sin seguirlos. */
    suspend fun delete(entry: RemoteEntry): Unit = withContext(io) {
        currentCoroutineContext().ensureActive()
        if (entry.type == EntryType.DIRECTORY) {
            call { entries(entry.path) }.forEach { delete(it) }
            call { removeDirectory(entry.path) }
        } else {
            call { removeFile(entry.path) }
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
                call { entries(entry.path) }.forEach { downloadInto(it, target, tally) }
            }
            EntryType.FILE -> downloadFile(entry, into, tally)
            EntryType.SYMLINK -> {
                // Seguir enlaces a directorios podría entrar en un ciclo: solo se siguen a archivos.
                val target = call { stat(entry.path) }
                if (target?.type == EntryType.FILE) {
                    downloadFile(entry.copy(size = target.size), into, tally)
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
            read(entry.path) { input ->
                target.open().use { output -> copy(input, output, entry.path, entry.size, tally) }
            }
        } catch (t: Throwable) {
            runCatching { target.delete() }
            throw t
        }
    }

    private suspend fun uploadInto(source: LocalSource, remoteDir: String, onConflict: OnConflict, tally: Tally) {
        currentCoroutineContext().ensureActive()
        val path = join(remoteDir, requireSafeName(source.name))
        val existing = call { stat(path) }
        val sameKind = existing == null || (existing.type == EntryType.DIRECTORY) == source.isDirectory
        if (!sameKind || (existing != null && !source.isDirectory && onConflict != OnConflict.OVERWRITE)) {
            if (onConflict == OnConflict.FAIL) throw SshFailure.AlreadyExists(path)
            tally.skipped += path
            return
        }
        if (source.isDirectory) {
            if (existing == null) call { makeDirectory(path) }
            source.children().forEach { uploadInto(it, path, onConflict, tally) }
            return
        }
        source.open().use { input ->
            write(path, isNew = existing == null) { output -> copy(input, output, path, source.size, tally) }
        }
    }

    private suspend fun findConflicts(source: LocalSource, remoteDir: String, found: MutableList<String>) {
        currentCoroutineContext().ensureActive()
        val path = join(remoteDir, requireSafeName(source.name))
        val existing = call { stat(path) } ?: return
        if (source.isDirectory && existing.type == EntryType.DIRECTORY) {
            source.children().forEach { findConflicts(it, path, found) }
        } else {
            found += path
        }
    }

    /** Ruta de [name] en [dir], comprobando que no la ocupa nada. */
    private fun freePath(dir: String, name: String): String {
        val path = join(dir, requireSafeName(name))
        if (isTaken(path)) throw SshFailure.AlreadyExists(path)
        return path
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

    private class Tally(val onProgress: (TransferProgress) -> Unit) {
        var files = 0
        var bytes = 0L
        val skipped = mutableListOf<String>()
        fun report() = TransferReport(files, bytes, skipped.toList())
    }

    companion object {
        private const val CHUNK_SIZE = 32 * 1024

        fun join(dir: String, name: String): String = if (dir.endsWith("/")) dir + name else "$dir/$name"

        /** Un servidor malicioso podría anunciar `../../x` para escribir fuera del destino. */
        fun requireSafeName(name: String): String {
            if (name.isEmpty() || name == "." || name == ".." || '/' in name || '\u0000' in name) {
                throw IOException("Nombre de archivo no válido: $name")
            }
            return name
        }
    }
}
