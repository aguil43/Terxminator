package dev.terxminator.aurx

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileNotFoundException

internal const val MAX_INDEX = 5 * 1024 * 1024
internal const val MAX_LINE_FILE = 1024

/**
 * Los repositorios: abrir un índice firmado. [trustedKeys] son las llaves de confianza; [appVersion], el
 * versionCode de la app.
 */
class AurxEngine(
    private val trustedKeys: List<TrustedKey>,
    private val serials: SerialStore,
    private val appVersion: Long,
) {
    /**
     * El índice de [index], con su `.sig` al lado. [key] añade una llave de confianza solo esta vez. La firma se
     * comprueba antes de interpretar nada. Los pedidos con --index son de pruebas: no comprueban ni guardan el
     * serial. El predeterminado debe llamarse como se espera, porque el serial se guarda por nombre.
     */
    fun load(index: IndexLocation, key: File?, checkCancelled: () -> Unit = {}): Index {
        // La de --key, primero: vale para cualquier repositorio, aunque la app ya la tenga para uno solo.
        val keys = listOfNotNull(key?.let { readKey(it, checkCancelled) }) +
            trustedKeys.map { PublicKey.parse(it.line, it.repository) }
        val source = index.source
        val name = index.name
        val data = source.read(name, MAX_INDEX, checkCancelled)
            ?: fail("No existe el índice: ${index.label}")
        val signature = source.read("$name.sig", MAX_LINE_FILE, checkCancelled)
            ?: throw AurxException(Exit.UNTRUSTED, "Falta la firma del índice ($name.sig)")
        val signer = verifyIndex(data, signature.decodeToString(), keys)
        checkCancelled()
        val parsed = parseIndex(data)
        if (signer.repository != null && signer.repository != parsed.repository) {
            throw AurxException(Exit.UNTRUSTED, "La llave ${signer.id} no puede firmar el repositorio «${parsed.repository}»")
        }
        if (index.repository != null) {
            if (index.repository.name != parsed.repository) {
                throw AurxException(Exit.UNTRUSTED, "El índice es de «${parsed.repository}», no de «${index.repository.name}»")
            }
            serials.accept(parsed.repository, parsed.serial)
        }
        return parsed
    }

    /** Lo que impide usar [entry] con esta versión de la app, o null. */
    fun incompatibility(entry: PackageEntry): String? =
        if (entry.type !in INSTALLABLE || entry.minApp > appVersion) {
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
