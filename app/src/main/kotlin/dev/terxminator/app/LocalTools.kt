package dev.terxminator.app

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption

/**
 * Programas que trae la app, como bibliotecas: Android 10+ no deja ejecutar archivos de la carpeta de
 * datos, pero sí los que instala del APK en nativeLibraryDir. Cada nombre se enlaza a su biblioteca;
 * Android comprueba el archivo final, así que el enlace se puede ejecutar.
 */
val LOCAL_TOOLS = mapOf(
    "nvim" to "libnvim.so",
    "vi" to "libnvim.so",
    "vim" to "libnvim.so",
    "aurx" to "libaurx.so",
)

/**
 * Pone en [bin] un enlace por cada programa de [tools] hacia su biblioteca en [libDir]. Se llama al abrir
 * cada shell: libDir cambia con cada actualización de la app, y un enlace viejo apuntaría a la nada.
 * Lo que el usuario haya puesto con ese nombre (un archivo, una carpeta) no se toca.
 * Devuelve los programas que quedaron enlazados.
 */
fun linkTools(libDir: File, bin: File, tools: Map<String, String> = LOCAL_TOOLS): List<String> {
    bin.mkdirs()
    return tools.filter { (name, library) ->
        val target = File(libDir, library).toPath()
        val link = File(bin, name).toPath()
        try {
            when {
                !Files.exists(target) -> false // no viene en este APK: no dejar un enlace roto
                Files.isSymbolicLink(link) -> {
                    if (Files.readSymbolicLink(link) != target) {
                        Files.delete(link)
                        Files.createSymbolicLink(link, target)
                    }
                    true
                }
                Files.exists(link, LinkOption.NOFOLLOW_LINKS) -> false // del usuario
                else -> {
                    Files.createSymbolicLink(link, target)
                    true
                }
            }
        } catch (_: IOException) {
            false
        }
    }.keys.toList()
}

/** Donde van los enlaces de [linkTools]: la carpeta de programas del usuario, primera en el PATH. */
fun localBin(home: File) = File(home, ".local/bin")
