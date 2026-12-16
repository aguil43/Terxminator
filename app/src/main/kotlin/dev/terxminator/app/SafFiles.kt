package dev.terxminator.app

import android.content.ContentResolver
import androidx.documentfile.provider.DocumentFile
import dev.terxminator.ssh.LocalDirectory
import dev.terxminator.ssh.LocalFile
import dev.terxminator.ssh.LocalSource
import java.io.IOException

/** Adaptadores entre el SFTP y el Storage Access Framework. */
class SafSource(private val file: DocumentFile, private val resolver: ContentResolver) : LocalSource {
    override val name: String = file.name ?: throw IOException("El documento no tiene nombre")
    override val isDirectory: Boolean = file.isDirectory
    override val size: Long get() = file.length()
    override fun children(): List<LocalSource> = file.listFiles().map { SafSource(it, resolver) }
    override fun open() = resolver.openInputStream(file.uri) ?: throw IOException("No se pudo leer $name")
}

class SafDirectory(private val dir: DocumentFile, private val resolver: ContentResolver) : LocalDirectory {
    override fun directory(name: String): LocalDirectory {
        val child = dir.findFile(name)?.takeIf { it.isDirectory } ?: dir.createDirectory(name)
        return SafDirectory(child ?: throw IOException("No se pudo crear $name"), resolver)
    }

    /** Si el nombre ya existe, el proveedor crea «nombre (1)»: una descarga nunca sobrescribe. */
    override fun createFile(name: String): LocalFile {
        val file = dir.createFile("application/octet-stream", name)
            ?: throw IOException("No se pudo crear $name")
        return object : LocalFile {
            override fun open() =
                resolver.openOutputStream(file.uri) ?: throw IOException("No se pudo escribir $name")
            override fun delete() { file.delete() }
        }
    }
}
