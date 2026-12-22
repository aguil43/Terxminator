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
    private val runtime = File("/data/app/files/nvim/0.13.0-abc/runtime")
    private val aurx = File("/data/app/files/aurx")
    private val paths = LocalPaths(home, tmp, tmp, rc, bin, runtime, aurx)

    @Test
    fun startsInTheHomeOfTheAppWithTheSystemVariables() {
        val command = localShell(paths, mapOf("PATH" to "/product/bin:/system/bin", "HOME" to "/", "ANDROID_ROOT" to "/system"))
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
        assertEquals("${bin.path}:/system/bin:/system/xbin", localShell(paths, emptyMap()).env["PATH"])
    }

    @Test
    fun neovimFindsItsRuntimeAndKeepsItsFilesInTheHome() {
        val env = localShell(paths, emptyMap()).env
        assertEquals(runtime.path, env["VIMRUNTIME"])
        assertEquals("/data/app/files/home/.config", env["XDG_CONFIG_HOME"])
        assertEquals("/data/app/files/home/.local/share", env["XDG_DATA_HOME"])
        assertEquals("/data/app/files/home/.local/state", env["XDG_STATE_HOME"])
        assertEquals(tmp.path, env["XDG_CACHE_HOME"])
        assertEquals("truecolor", env["COLORTERM"])
        assertEquals("nvim", env["EDITOR"])
        assertEquals("nvim", env["VISUAL"])
    }

    @Test
    fun theAppVariablesWinOverTheInheritedOnes() {
        val env = localShell(paths, mapOf("VIMRUNTIME" to "/otra", "TERM" to "dumb", "TMPDIR" to "/tmp")).env
        assertEquals(runtime.path, env["VIMRUNTIME"])
        assertEquals("xterm-256color", env["TERM"])
        assertEquals(tmp.path, env["TMPDIR"])
    }

    @Test
    fun aurxFindsItsSocketOutsideTheHome() {
        assertEquals(aurx.path, localShell(paths, mapOf("AURX_DIR" to "/otra")).env["AURX_DIR"])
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
