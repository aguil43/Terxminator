package dev.terxminator.session.local

import dev.terxminator.ssh.EntryType
import dev.terxminator.ssh.LocalDirectory
import dev.terxminator.ssh.LocalFile
import dev.terxminator.ssh.LocalSource
import dev.terxminator.ssh.OnConflict
import dev.terxminator.ssh.RemoteEntry
import dev.terxminator.ssh.SshFailure
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files

class HomeFilesTest {
    @get:Rule val tmp = TemporaryFolder()
    private lateinit var home: File
    private lateinit var outside: File
    private lateinit var files: HomeFiles

    @Before fun prepare() {
        home = tmp.newFolder("home")
        outside = tmp.newFolder("databases")
        File(outside, "secreto.db").writeText("secreto")
        files = HomeFiles(home)
    }

    private fun link(name: String, target: File) = Files.createSymbolicLink(File(home, name).toPath(), target.toPath())

    private inline fun <reified T : Throwable> failure(crossinline block: suspend () -> Unit): T =
        assertThrows(T::class.java) { runBlocking { block() } }

    private suspend fun entry(name: String, dir: String = "~"): RemoteEntry = files.list(dir).single { it.name == name }

    @Test fun listsFoldersFirstWithPathsFromHome() = runBlocking {
        File(home, "b.txt").writeText("hola")
        File(home, "z").mkdir()
        link("enlace", File(home, "b.txt"))
        assertEquals("~", files.home())
        assertEquals(
            listOf("~/z" to EntryType.DIRECTORY, "~/b.txt" to EntryType.FILE, "~/enlace" to EntryType.SYMLINK),
            files.list("~").map { it.path to it.type },
        )
        assertEquals(4L, entry("b.txt").size)
    }

    @Test fun goesUpButNeverAboveHome() = runBlocking {
        File(home, "a/b").mkdirs()
        assertEquals("~/a", files.resolve("~/a/b/.."))
        assertEquals("~", files.resolve("~/a/.."))
        for (path in listOf("~/..", "~/../databases", "~/a/../../databases", "/etc", "~x", outside.path)) {
            assertTrue(path, failure<IOException> { files.resolve(path) }.message!!.startsWith("Fuera de la carpeta"))
            failure<IOException> { files.list(path) }
        }
    }

    @Test fun doesNotFollowLinksOutOfHome() = runBlocking {
        link("datos", outside)
        link("db", File(outside, "secreto.db"))
        failure<IOException> { files.list("~/datos") }
        failure<IOException> { files.createDirectory("~/datos", "x") }

        val target = tmp.newFolder("exportado")
        val report = files.download(entry("db"), Directory(target))
        assertEquals(listOf("~/db"), report.skipped)
        failure<IOException> { files.upload(Source("db", "pisado"), "~", OnConflict.OVERWRITE) }
        failure<IOException> { files.upload(Source("secreto.db", "pisado"), "~/datos", OnConflict.OVERWRITE) }

        files.delete(entry("datos"))
        files.delete(entry("db"))
        assertEquals("secreto", File(outside, "secreto.db").readText())
        assertTrue(files.list("~").isEmpty())
    }

    @Test fun deletesATreeWithoutFollowingItsLinks() = runBlocking {
        File(home, "a/b").mkdirs()
        File(home, "a/b/c.txt").writeText("x")
        Files.createSymbolicLink(File(home, "a/fuera").toPath(), outside.toPath())
        files.delete(entry("a"))
        assertFalse(File(home, "a").exists())
        assertTrue(File(outside, "secreto.db").exists())
    }

    @Test fun createsAndRenamesWithoutReplacing() = runBlocking {
        File(home, "a.txt").writeText("a")
        link("roto", File(home, "nada"))
        files.createDirectory("~", "nueva")
        files.rename(entry("nueva"), "carpeta")
        assertTrue(File(home, "carpeta").isDirectory)
        for (taken in listOf("a.txt", "roto")) {
            assertEquals("Ya existe: ~/$taken", failure<SshFailure.AlreadyExists> { files.createDirectory("~", taken) }.message)
            failure<SshFailure.AlreadyExists> { files.rename(entry("carpeta"), taken) }
        }
        for (name in listOf("", ".", "..", "x/y")) failure<IOException> { files.createDirectory("~", name) }
    }

    @Test fun importsTreesAndReportsConflicts() = runBlocking {
        val tree = Source("docs", children = listOf(Source("a.txt", "nuevo"), Source("b.txt", "b")))
        File(home, "docs").mkdir()
        File(home, "docs/a.txt").writeText("original largo")
        assertEquals(listOf("~/docs/a.txt"), files.conflicts(tree, "~"))

        assertEquals(listOf("~/docs/a.txt"), files.upload(tree, "~", OnConflict.SKIP).skipped)
        assertEquals("original largo", File(home, "docs/a.txt").readText())
        assertEquals("b", File(home, "docs/b.txt").readText())

        assertEquals(2, files.upload(tree, "~", OnConflict.OVERWRITE).files)
        assertEquals("nuevo", File(home, "docs/a.txt").readText())
    }

    @Test fun aBrokenLinkCountsAsAConflict() = runBlocking {
        link("a.txt", File(home, "nada"))
        assertEquals(listOf("~/a.txt"), files.conflicts(Source("a.txt", "x"), "~"))
    }

    @Test fun aFailedImportLeavesNoPartialFile() {
        val failing = object : LocalSource by Source("a.txt", "x") {
            override fun open() = object : InputStream() {
                var left = 100
                override fun read() = if (left-- > 0) 1 else throw IOException("se cortó")
            }
        }
        assertEquals("se cortó", failure<IOException> { files.upload(failing, "~") }.message)
        assertFalse(File(home, "a.txt").exists())
    }

    @Test fun exportsTreesAndInnerLinksToFiles() = runBlocking {
        File(home, "a/b").mkdirs()
        File(home, "a/b/c.txt").writeText("ñ")
        Files.createSymbolicLink(File(home, "a/enlace").toPath(), File(home, "a/b/c.txt").toPath())
        val target = tmp.newFolder("exportado")
        assertEquals(2, files.download(entry("a"), Directory(target)).files)
        assertEquals("ñ", File(target, "a/b/c.txt").readText())
        assertEquals("ñ", File(target, "a/enlace").readText())
    }

    @Test fun recreatesHomeIfTheShellDeletedIt() = runBlocking {
        home.delete()
        assertTrue(files.list(files.home()).isEmpty())
    }

    @Test fun goesBackToTheNearestFolderIfTheShellDeletedTheCurrentOne() = runBlocking {
        File(home, "a").mkdir()
        assertEquals("~/a", files.resolve("~/a/b/c"))
        assertEquals("~/a", files.resolve("~/a/b/.."))
        home.deleteRecursively()
        assertEquals("~", files.resolve("~/a/b/.."))
        assertTrue(home.isDirectory)
    }

    @Test fun errorsDoNotShowInternalPaths() {
        assertEquals("No existe: ~/nada", failure<IOException> { files.list("~/nada") }.message)
    }

    private class Source(
        override val name: String,
        private val text: String = "",
        private val children: List<LocalSource>? = null,
    ) : LocalSource {
        override val isDirectory = children != null
        override val size get() = text.length.toLong()
        override fun children() = children.orEmpty()
        override fun open(): InputStream = text.byteInputStream()
    }

    private class Directory(private val dir: File) : LocalDirectory {
        override fun directory(name: String) = Directory(File(dir, name).apply { mkdirs() })
        override fun createFile(name: String) = object : LocalFile {
            private val file = File(dir, name)
            override fun open() = file.outputStream()
            override fun delete() { file.delete() }
        }
    }
}
