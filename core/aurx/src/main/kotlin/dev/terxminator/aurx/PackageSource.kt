package dev.terxminator.aurx

import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream

/** De dónde salen el índice, su firma y los paquetes. */
interface PackageSource {
    /** Lanza [FileNotFoundException] si [path] (relativa) no está. */
    @Throws(IOException::class)
    fun open(path: String): InputStream
}

/** Lo que viaja en el APK; [openAsset] abre un archivo de esa carpeta. */
class BundledSource(private val openAsset: (String) -> InputStream) : PackageSource {
    override fun open(path: String) = openAsset(path)
}

/** Una carpeta de la tablet. */
class FolderSource(private val folder: File) : PackageSource {
    override fun open(path: String): InputStream {
        val file = File(folder, path)
        // Solo archivos: abrir una tubería se quedaría esperando.
        if (!Rules.isRelativePath(path) || !file.isFile) throw FileNotFoundException(file.path)
        return file.inputStream()
    }
}
