package dev.terxminator.app

import dev.terxminator.session.local.PtyCommand
import java.io.File

/**
 * Rutas de la shell local: [home] es la carpeta personal; [tmp] y [cache], de la app; [rc], lo que lee la
 * shell al empezar (ver [writeShellRc]); [bin], los programas de la app (ver [linkTools]); [runtime], el
 * de Neovim (ver [NvimRuntime]); [aurx], la carpeta del gestor de paquetes, con su socket (ver [AurxServer]).
 */
data class LocalPaths(
    val home: File,
    val tmp: File,
    val cache: File,
    val rc: File,
    val bin: File,
    val runtime: File,
    val aurx: File,
)

/**
 * La shell que trae Android, en [LocalPaths.home]. Con `-sh` lee `~/.profile` al empezar, y después el rc,
 * como interactiva. Se parte de [inherited] porque los programas del sistema necesitan sus variables
 * (ANDROID_ROOT…). Los programas de la app van primeros en el PATH, y Neovim guarda su configuración y
 * sus datos dentro de ~, donde se ven en el panel de archivos y entran en la copia de seguridad.
 */
fun localShell(paths: LocalPaths, inherited: Map<String, String>) = PtyCommand(
    path = SHELL,
    argv = listOf("-sh"),
    env = inherited + mapOf(
        "PATH" to "${paths.bin.path}:${inherited["PATH"] ?: "/system/bin:/system/xbin"}",
        "HOME" to paths.home.path,
        "TMPDIR" to paths.tmp.path,
        "SHELL" to SHELL,
        "TERM" to "xterm-256color",
        "COLORTERM" to "truecolor", // libvterm pinta los colores de 24 bits
        "LANG" to "C.UTF-8",
        "ENV" to paths.rc.path,
        "EDITOR" to "nvim",
        "VISUAL" to "nvim",
        "VIMRUNTIME" to paths.runtime.path,
        "AURX_DIR" to paths.aurx.path,
        "XDG_CONFIG_HOME" to File(paths.home, ".config").path,
        "XDG_DATA_HOME" to File(paths.home, ".local/share").path,
        "XDG_STATE_HOME" to File(paths.home, ".local/state").path,
        "XDG_CACHE_HOME" to paths.cache.path, // se puede borrar sin perder nada
    ),
    directory = paths.home.path,
)

private const val SHELL = "/system/bin/sh"

/**
 * Escribe en [file] lo que la shell interactiva lee al empezar: lo de Android y un prompt que muestra
 * la carpeta personal como `~` (y el código de salida si no es 0, como el de Android). Al final lee
 * `~/.mkshrc`, para que el usuario añada lo suyo. Se reescribe en cada sesión.
 */
fun writeShellRc(file: File): File {
    file.parentFile?.mkdirs()
    file.writeText(SHELL_RC)
    return file
}

/** mksh: `${|…}` ejecuta el bloque al pintar el prompt y escribe REPLY. */
private val SHELL_RC = """
    [ -r /system/etc/mkshrc ] && . /system/etc/mkshrc
    PS1='${'$'}{|
    	local e=${'$'}? p=${'$'}PWD
    	case ${'$'}p in
    	"${'$'}HOME") p=\~ ;;
    	"${'$'}HOME"/*) p=\~${'$'}{p#"${'$'}HOME"} ;;
    	esac
    	(( e )) && REPLY+="${'$'}e|"
    	REPLY+="${'$'}p \${'$'} "
    	return ${'$'}e
    }'
    [ -r ~/.mkshrc ] && . ~/.mkshrc
""".trimIndent() + "\n"
