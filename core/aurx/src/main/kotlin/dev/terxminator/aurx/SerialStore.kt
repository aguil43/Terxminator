package dev.terxminator.aurx

import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * El último `serial` visto de cada repositorio, en [file] (repos.json): un índice antiguo, aunque esté
 * bien firmado, podría traer de vuelta paquetes ya corregidos.
 */
class SerialStore(private val file: File) {
    /** Rechaza un [serial] menor que el guardado; si es mayor, lo guarda. */
    @Synchronized
    @Throws(IOException::class)
    fun accept(repository: String, serial: Long) {
        val serials = read()
        val known = if (!serials.has(repository)) 0L else {
            val value = serials.opt(repository)
            if (value !is Int && value !is Long) corrupt()
            (value as Number).toLong()
        }
        if (serial < known) {
            throw AurxException(Exit.UNTRUSTED, "Índice antiguo de «$repository» (serial $serial, ya se vio el $known)")
        }
        if (serial == known) return
        serials.put(repository, serial)
        file.parentFile?.mkdirs()
        val temporary = File(file.path + ".tmp")
        temporary.outputStream().use {
            it.write(serials.toString().toByteArray())
            it.fd.sync()
        }
        Files.move(temporary.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE)
    }

    private fun read(): JSONObject {
        if (!file.exists()) return JSONObject()
        return try {
            JSONObject(file.readText())
        } catch (_: JSONException) {
            corrupt()
        }
    }

    private fun corrupt(): Nothing =
        throw AurxException(Exit.ERROR, "${file.path} está dañado; bórralo para volver a empezar")
}
