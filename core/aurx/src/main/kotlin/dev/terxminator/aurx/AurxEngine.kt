package dev.terxminator.aurx

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileNotFoundException

internal const val MAX_INDEX = 5 * 1024 * 1024
internal const val MAX_LINE_FILE = 1024
private const val INDEX = "index.json"

/**
 * Los repositorios: abrir un índice firmado. [bundled] es el índice que
 * viaja en la app; [trustedKeys], las líneas de las llaves de confianza; [appVersion], su versionCode.
 */
class AurxEngine(
    private val bundled: PackageSource,
    private val trustedKeys: List<String>,
    private val serials: SerialStore,
    private val appVersion: Long,
) {
    /**
     * El índice de la app o, si se da [index], ese, con su `.sig` al lado. [key] añade una llave de confianza
     * solo esta vez. La firma se comprueba antes de interpretar nada. Los índices de [index] son de pruebas:
     * no comprueban ni guardan el serial.
     */
    fun load(index: IndexLocation?, key: File?, checkCancelled: () -> Unit = {}): Index {
        val keys = trustedKeys.map(PublicKey::parse) + listOfNotNull(key?.let { readKey(it, checkCancelled) })
        val source = source(index)
        val name = index?.name ?: INDEX
        val data = source.read(name, MAX_INDEX, checkCancelled)
            ?: fail("No existe el índice: ${index?.label ?: name}")
        val signature = source.read("$name.sig", MAX_LINE_FILE, checkCancelled)
            ?: throw AurxException(Exit.UNTRUSTED, "Falta la firma del índice ($name.sig)")
        verifyIndex(data, signature.decodeToString(), keys)
        checkCancelled()
        return parseIndex(data).also { if (index == null) serials.accept(it.repository, it.serial) }
    }

    /** De donde salen los paquetes de [load]: las rutas del índice son relativas a él. */
    fun source(index: IndexLocation?): PackageSource = index?.source ?: bundled

    /** Lo que impide usar [entry] con esta versión de la app, o null. */
    fun incompatibility(entry: PackageEntry): String? =
        if (entry.type != HOME_OVERLAY || entry.minApp > appVersion) {
            "este paquete necesita una versión más nueva de Terxminator"
        } else {
            null
        }

    private fun readKey(file: File, checkCancelled: () -> Unit): PublicKey {
        val bytes = FolderSource(file.absoluteFile.parentFile ?: File("/")).read(file.name, MAX_LINE_FILE, checkCancelled)
            ?: fail("No existe la llave: ${file.path}")
        return PublicKey.parse(bytes.decodeToString())
    }

    /** Null si no está. El límite se mide al leer, no por el tamaño que declare el archivo. */
    private fun PackageSource.read(path: String, max: Int, checkCancelled: () -> Unit): ByteArray? = try {
        fun tooLarge(): Nothing = fail("$path es demasiado grande (máximo ${max / 1024} KB)")
        val stream = try {
            open(path, max.toLong())
        } catch (_: TooLarge) {
            tooLarge()
        }
        stream.use { input ->
            val all = ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            while (true) {
                checkCancelled()
                val count = input.read(buffer)
                if (count < 0) break
                if (all.size() + count > max) tooLarge()
                all.write(buffer, 0, count)
            }
            all.toByteArray()
        }
    } catch (_: FileNotFoundException) {
        null
    }

    private fun fail(message: String): Nothing = throw AurxException(Exit.ERROR, message)
}
