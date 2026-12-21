package dev.terxminator.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class NvimRuntimeTest {
    @get:Rule val folder = TemporaryFolder()

    private val root by lazy { File(folder.root, "nvim") }
    private var opened = 0

    private fun zip(vararg entries: Pair<String, String>): ByteArray = ByteArrayOutputStream().also { bytes ->
        ZipOutputStream(bytes).use { zip ->
            entries.forEach { (name, text) ->
                zip.putNextEntry(ZipEntry(name))
                zip.write(text.toByteArray())
                zip.closeEntry()
            }
        }
    }.toByteArray()

    private val v1 = zip("doc/tags" to "help", "syntax/vim/generated.vim" to "syn", "filetype.lua" to "ft")

    private fun runtime(version: String, bytes: ByteArray, stream: (ByteArray) -> InputStream = ::ByteArrayInputStream) =
        NvimRuntime(root, version) { opened++; stream(bytes) }

    @Test
    fun theFirstTimeItExtractsTheRuntime() {
        val dir = runtime("0.13.0-a", v1).install()
        assertEquals(File(root, "0.13.0-a/runtime"), dir)
        assertEquals("help", File(dir, "doc/tags").readText())
        assertEquals("syn", File(dir, "syntax/vim/generated.vim").readText())
        assertEquals(listOf("0.13.0-a"), root.list()!!.toList())
    }

    @Test
    fun withTheSameVersionItDoesNotExtractAgain() {
        runtime("0.13.0-a", v1).install()
        File(root, "0.13.0-a/runtime/doc/tags").writeText("cambiado")
        runtime("0.13.0-a", v1).install()
        assertEquals(1, opened)
        assertEquals("cambiado", File(root, "0.13.0-a/runtime/doc/tags").readText())
    }

    @Test
    fun aNewVersionReplacesTheOldOne() {
        runtime("0.13.0-a", v1).install()
        val dir = runtime("0.13.0-b", zip("doc/tags" to "nueva")).install()
        assertEquals("nueva", File(dir, "doc/tags").readText())
        assertEquals(listOf("0.13.0-b"), root.list()!!.toList())
    }

    @Test
    fun aCutHalfwayLeavesNothingAndTheNextAttemptWorks() {
        val broken = runtime("0.13.0-a", v1) { bytes ->
            object : InputStream() {
                var read = 0
                override fun read(): Int = if (++read > bytes.size / 2) throw IOException("cortado") else bytes[read - 1].toInt() and 0xff
            }
        }
        try {
            broken.install()
            fail("debía fallar")
        } catch (_: IOException) {
        }
        assertFalse(File(root, "0.13.0-a").exists())
        assertEquals(emptyList<String>(), root.list()!!.toList()) // ni la carpeta temporal
        assertEquals("help", File(runtime("0.13.0-a", v1).install(), "doc/tags").readText())
    }

    @Test
    fun aZipThatGoesOutOfTheRuntimeIsRejected() {
        for (name in listOf("../fuera", "doc/../../fuera", "/absoluta", "a\\b", "a//b", "./x")) {
            try {
                runtime("0.13.0-$name".hashCode().toString(), zip(name to "x")).install()
                fail("aceptó $name")
            } catch (_: IOException) {
            }
        }
        assertFalse(File(folder.root, "fuera").exists())
        assertEquals(emptyList<String>(), root.list()!!.toList())
    }

    @Test
    fun theParsersAreLinkedWhereNeovimLooksForThem() {
        val libDir = folder.newFolder("lib").apply {
            listOf("libts_c.so", "libts_lua.so", "libnvim.so", "libterxpty.so").forEach { File(this, it).writeText(it) }
        }
        val dir = runtime("0.13.0-a", v1).install()
        assertEquals(listOf("c.so", "lua.so"), linkParsers(libDir, dir))
        assertEquals(File(libDir, "libts_lua.so"), Files.readSymbolicLink(File(dir, "parser/lua.so").toPath()).toFile())
        assertEquals(listOf("c.so", "lua.so"), File(dir, "parser").list()!!.sorted())
        assertTrue(File(dir, "parser/c.so").readText() == "libts_c.so")
    }
}
