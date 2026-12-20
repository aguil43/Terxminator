package dev.terxminator.app

import dev.terxminator.session.local.PtyCommand
import java.io.File

/**
 * La shell que trae Android. [home] y [tmp] son de la app. Con `-sh` lee `~/.profile` al empezar.
 * Se parte de [inherited] porque los programas del sistema necesitan sus variables (ANDROID_ROOT…).
 */
fun localShell(home: File, tmp: File, inherited: Map<String, String>) = PtyCommand(
    path = SHELL,
    argv = listOf("-sh"),
    env = inherited + mapOf(
        "PATH" to (inherited["PATH"] ?: "/system/bin:/system/xbin"),
        "HOME" to home.path,
        "TMPDIR" to tmp.path,
        "SHELL" to SHELL,
        "TERM" to "xterm-256color",
        "LANG" to "C.UTF-8",
    ),
    directory = home.path,
)

private const val SHELL = "/system/bin/sh"
