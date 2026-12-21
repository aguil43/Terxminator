package dev.terxminator.app

import dev.terxminator.session.local.PtyCommand
import java.io.File

/**
 * La shell que trae Android. [home] y [tmp] son de la app. Con `-sh` lee `~/.profile` al empezar, y
 * después [rc] (ver [writeShellRc]), como interactiva.
 * Se parte de [inherited] porque los programas del sistema necesitan sus variables (ANDROID_ROOT…).
 * [bin] (los programas de la app, ver [linkTools]) va primera en el PATH.
 */
fun localShell(home: File, tmp: File, rc: File, bin: File, inherited: Map<String, String>) = PtyCommand(
    path = SHELL,
    argv = listOf("-sh"),
    env = inherited + mapOf(
        "PATH" to "${bin.path}:${inherited["PATH"] ?: "/system/bin:/system/xbin"}",
        "HOME" to home.path,
        "TMPDIR" to tmp.path,
        "SHELL" to SHELL,
        "TERM" to "xterm-256color",
        "LANG" to "C.UTF-8",
        "ENV" to rc.path,
    ),
    directory = home.path,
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
