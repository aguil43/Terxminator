package dev.terxminator.app

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

class LocalShellTest {
    private val home = File("/data/app/files/home")
    private val tmp = File("/data/app/cache")

    @Test
    fun startsInTheHomeOfTheAppWithTheSystemVariables() {
        val command = localShell(home, tmp, mapOf("PATH" to "/product/bin:/system/bin", "HOME" to "/", "ANDROID_ROOT" to "/system"))
        assertEquals("/system/bin/sh", command.path)
        assertEquals(home.path, command.directory)
        assertEquals(home.path, command.env["HOME"])
        assertEquals(tmp.path, command.env["TMPDIR"])
        assertEquals("xterm-256color", command.env["TERM"])
        assertEquals("/product/bin:/system/bin", command.env["PATH"])
        assertEquals("/system", command.env["ANDROID_ROOT"])
    }

    @Test
    fun hasAPathEvenIfTheAppHasNone() {
        assertEquals("/system/bin:/system/xbin", localShell(home, tmp, emptyMap()).env["PATH"])
    }
}
