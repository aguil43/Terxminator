package dev.terxminator.ssh

import kotlinx.coroutines.CoroutineDispatcher
import net.schmizz.sshj.sftp.FileMode
import net.schmizz.sshj.sftp.OpenMode
import net.schmizz.sshj.sftp.Response
import net.schmizz.sshj.sftp.SFTPClient
import net.schmizz.sshj.sftp.SFTPException
import java.io.InputStream
import java.io.OutputStream
import java.util.EnumSet

/** Archivos del servidor, por SFTP. */
class SftpSession internal constructor(
    private val client: SFTPClient,
    io: CoroutineDispatcher,
) : FileAccess(io) {
    override suspend fun home(): String = call { client.canonicalize(".") }

    override suspend fun resolve(path: String): String = call { client.canonicalize(path) }

    override suspend fun <T> call(block: () -> T): T = sshCall(io, block)

    override fun entries(path: String): List<RemoteEntry> =
        client.ls(path).filter { it.name != "." && it.name != ".." }.map {
            RemoteEntry(
                path = join(path, requireSafeName(it.name)),
                name = it.name,
                type = it.attributes.type.toEntryType(),
                size = it.attributes.size,
                modifiedEpochSeconds = it.attributes.mtime,
            )
        }

    override fun stat(path: String): Stat? =
        client.statExistence(path)?.let { Stat(it.type.toEntryType(), it.size) }

    override fun isTaken(path: String): Boolean = try {
        client.lstat(path)
        true
    } catch (e: SFTPException) {
        if (e.statusCode != Response.StatusCode.NO_SUCH_FILE) throw e
        false
    }

    override fun makeDirectory(path: String) = client.mkdir(path)
    override fun move(from: String, to: String) = client.rename(from, to)
    override fun removeDirectory(path: String) = client.rmdir(path)
    override fun removeFile(path: String) = client.rm(path)

    override suspend fun read(path: String, use: suspend (InputStream) -> Unit) {
        client.open(path).use { remote ->
            remote.ReadAheadRemoteFileInputStream(MAX_IN_FLIGHT).use { use(it) }
        }
    }

    override suspend fun write(path: String, isNew: Boolean, use: suspend (OutputStream) -> Unit) {
        val modes = EnumSet.of(OpenMode.WRITE, OpenMode.CREAT)
        modes += if (isNew) OpenMode.EXCL else OpenMode.TRUNC
        val remote = client.open(path, modes)
        try {
            remote.use {
                val output = it.RemoteFileOutputStream(0, MAX_IN_FLIGHT)
                use(output)
                output.flush() // espera las confirmaciones pendientes del servidor
            }
        } catch (t: Throwable) {
            if (isNew) runCatching { client.rm(path) }
            throw t
        }
    }

    private companion object { const val MAX_IN_FLIGHT = 16 }
}

private fun FileMode.Type.toEntryType() = when (this) {
    FileMode.Type.DIRECTORY -> EntryType.DIRECTORY
    FileMode.Type.REGULAR -> EntryType.FILE
    FileMode.Type.SYMLINK -> EntryType.SYMLINK
    else -> EntryType.OTHER
}
