package dev.terxminator.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class LocalShellTest {
    private val home = File("/data/app/files/home")
    private val tmp = File("/data/app/cache")
    private val rc = File("/data/app/files/etc/mkshrc")
    private val bin = File("/data/app/files/home/.local/bin")

    @Test
    fun startsInTheHomeOfTheAppWithTheSystemVariables() {
        val command = localShell(home, tmp, rc, bin, mapOf("PATH" to "/product/bin:/system/bin", "HOME" to "/", "ANDROID_ROOT" to "/system"))
        assertEquals("/system/bin/sh", command.path)
        assertEquals(home.path, command.directory)
        assertEquals(home.path, command.env["HOME"])
        assertEquals(tmp.path, command.env["TMPDIR"])
        assertEquals("xterm-256color", command.env["TERM"])
        assertEquals("${bin.path}:/product/bin:/system/bin", command.env["PATH"])
        assertEquals("/system", command.env["ANDROID_ROOT"])
        assertEquals(rc.path, command.env["ENV"])
    }

    @Test
    fun hasAPathEvenIfTheAppHasNone() {
        assertEquals("${bin.path}:/system/bin:/system/xbin", localShell(home, tmp, rc, bin, emptyMap()).env["PATH"])
    }

    @get:Rule val folder = TemporaryFolder()

    @Test
    fun theRcKeepsAndroidsAndThenTheUsers() {
        val file = writeShellRc(File(folder.root, "etc/mkshrc"))
        val lines = file.readLines()
        assertEquals("[ -r /system/etc/mkshrc ] && . /system/etc/mkshrc", lines.first())
        assertEquals("[ -r ~/.mkshrc ] && . ~/.mkshrc", lines.last())
        assertTrue(lines.any { it.trim() == "\"\$HOME\") p=\\~ ;;" })
    }
}
