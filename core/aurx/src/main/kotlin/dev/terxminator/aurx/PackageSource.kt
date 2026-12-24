package dev.terxminator.aurx

import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream

/** De dónde salen el índice, su firma y los paquetes. */
interface PackageSource {
    /**
     * Lanza [FileNotFoundException] si [path] (relativa) no está, y [TooLarge] si ya se sabe que pasa de
     * [max] bytes. El límite lo mide de todos modos quien lee.
     */
    @Throws(IOException::class)
    fun open(path: String, max: Long): InputStream
}

/** El origen anuncia más de lo que se admite: no hace falta leerlo. */
class TooLarge : IOException()

/** El índice pedido con --index: [name] dentro de [source]; [label] es como se cuenta al usuario. */
class IndexLocation(val source: PackageSource, val name: String, val label: String)

/** Lo que viaja en el APK; [openAsset] abre un archivo de esa carpeta. */
class BundledSource(private val openAsset: (String) -> InputStream) : PackageSource {
    override fun open(path: String, max: Long) = openAsset(path)
}

/** Una carpeta de la tablet. */
class FolderSource(private val folder: File) : PackageSource {
    override fun open(path: String, max: Long): InputStream {
        val file = File(folder, path)
        // Solo archivos: abrir una tubería se quedaría esperando.
        if (!Rules.isRelativePath(path) || !file.isFile) throw FileNotFoundException(file.path)
        return file.inputStream()
    }
}
