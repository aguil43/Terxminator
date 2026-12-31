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

/** El repositorio que se usa sin --index: [url] es la de su index.json, que debe llamarse [name]. */
class Repository(val name: String, val url: String)

/**
 * Un índice: el archivo [name] de [source]; [label] es como se cuenta al usuario. [repository] es null si se
 * pidió con --index.
 */
class IndexLocation(
    val source: PackageSource,
    val name: String,
    val label: String,
    val repository: Repository? = null,
)

/** Una carpeta de la tablet. */
class FolderSource(private val folder: File) : PackageSource {
    override fun open(path: String, max: Long): InputStream {
        val file = File(folder, path)
        // Solo archivos: abrir una tubería se quedaría esperando.
        if (!Rules.isRelativePath(path) || !file.isFile) throw FileNotFoundException(file.path)
        return file.inputStream()
    }
}
