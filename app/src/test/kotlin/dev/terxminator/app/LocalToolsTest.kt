package dev.terxminator.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files

class LocalToolsTest {
    @get:Rule val folder = TemporaryFolder()

    private val libDir by lazy { folder.newFolder("lib").apply { File(this, "libnvim.so").writeText("elf") } }
    private val bin by lazy { localBin(folder.newFolder("home")) }

    private fun target(name: String) = Files.readSymbolicLink(File(bin, name).toPath()).toFile()

    @Test
    fun linksEveryNameToItsLibrary() {
        assertEquals(listOf("nvim", "vi", "vim"), linkTools(libDir, bin))
        for (name in listOf("nvim", "vi", "vim")) {
            assertEquals(File(libDir, "libnvim.so"), target(name))
            assertEquals("elf", File(bin, name).readText())
        }
    }

    @Test
    fun aSecondCallLeavesTheLinksAsTheyAre() {
        linkTools(libDir, bin)
        assertEquals(listOf("nvim", "vi", "vim"), linkTools(libDir, bin))
        assertEquals(File(libDir, "libnvim.so"), target("nvim"))
    }

    @Test
    fun afterAnUpdateTheLinksFollowTheNewLibraryFolder() {
        linkTools(libDir, bin)
        val updated = folder.newFolder("lib-2").apply { File(this, "libnvim.so").writeText("elf 2") }
        libDir.deleteRecursively() // Android borra la carpeta de la versión anterior
        linkTools(updated, bin)
        assertEquals(File(updated, "libnvim.so"), target("nvim"))
        assertEquals("elf 2", File(bin, "nvim").readText())
    }

    @Test
    fun whatTheUserPutThereIsKept() {
        bin.mkdirs()
        File(bin, "vim").writeText("#!/system/bin/sh\necho mío\n")
        File(bin, "vi").mkdir()
        assertEquals(listOf("nvim"), linkTools(libDir, bin))
        assertEquals("#!/system/bin/sh\necho mío\n", File(bin, "vim").readText())
        assertTrue(File(bin, "vi").isDirectory)
    }

    @Test
    fun linksAurxToItsClientButKeepsTheUsers() {
        File(libDir, "libaurx.so").writeText("cliente")
        linkTools(libDir, bin)
        assertEquals(File(libDir, "libaurx.so"), target("aurx"))
        Files.delete(File(bin, "aurx").toPath())
        File(bin, "aurx").writeText("mío")
        linkTools(libDir, bin)
        assertEquals("mío", File(bin, "aurx").readText())
    }

    @Test
    fun theLinksOfPackageCommandsAreNotTaken() {
        bin.mkdirs()
        // Un paquete instaló «vi» antes de que la app trajera un programa con ese nombre.
        val link = File(bin, "vi").toPath()
        Files.createSymbolicLink(link, File(libDir, "libaurx.so").toPath())
        assertEquals(listOf("nvim", "vim"), linkTools(libDir, bin))
        assertEquals(File(libDir, "libaurx.so"), target("vi"))
    }

    @Test
    fun aLibraryMissingFromTheApkLeavesNoBrokenLink() {
        assertEquals(emptyList<String>(), linkTools(libDir, bin, mapOf("lua" to "liblua.so")))
        assertFalse(Files.exists(File(bin, "lua").toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS))
    }
}
