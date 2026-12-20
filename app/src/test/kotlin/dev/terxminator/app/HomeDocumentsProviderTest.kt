package dev.terxminator.app

import android.app.Application
import android.content.ContentProvider
import android.content.ContentValues
import android.content.pm.ProviderInfo
import android.net.Uri
import android.os.Bundle
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.provider.DocumentsContract.Root
import androidx.documentfile.provider.DocumentFile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.io.FileNotFoundException
import java.nio.file.Files

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [31], application = Application::class) // Android 12, como la tablet; sin arrancar TerxApp
class HomeDocumentsProviderTest {
    private val context = RuntimeEnvironment.getApplication()
    private val resolver = context.contentResolver
    private val authority = HomeDocumentsProvider.authority(context)
    private val home = homeDirectory(context)
    private lateinit var provider: HomeDocumentsProvider

    @Before fun register() {
        val info = ProviderInfo().apply {
            authority = this@HomeDocumentsProviderTest.authority
            exported = true
            grantUriPermissions = true
            readPermission = android.Manifest.permission.MANAGE_DOCUMENTS
            writePermission = android.Manifest.permission.MANAGE_DOCUMENTS
        }
        provider = HomeDocumentsProvider().also { it.attachInfo(context, info) }
        Robolectric.buildContentProvider(ModernQueries::class.java).create(info).get().target = provider
        home.mkdirs()
    }

    /** Robolectric consulta con el formato anterior a Android 8, que DocumentsProvider rechaza. */
    class ModernQueries : ContentProvider() {
        lateinit var target: ContentProvider
        override fun onCreate() = true
        override fun query(uri: Uri, projection: Array<String>?, selection: String?, args: Array<String>?, order: String?) =
            target.query(uri, projection, Bundle.EMPTY, null)
        override fun call(method: String, arg: String?, extras: Bundle?) = target.call(method, arg, extras)
        override fun openFile(uri: Uri, mode: String) = target.openFile(uri, mode)
        override fun getType(uri: Uri) = target.getType(uri)
        override fun insert(uri: Uri, values: ContentValues?) = null
        override fun delete(uri: Uri, selection: String?, args: Array<String>?) = 0
        override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<String>?) = 0
    }

    private fun tree(id: String = "~"): DocumentFile =
        DocumentFile.fromTreeUri(context, DocumentsContract.buildTreeDocumentUri(authority, id))!!

    private fun link(name: String, target: File) = Files.createSymbolicLink(File(home, name).toPath(), target.toPath())

    @Test fun `el manifiesto la ofrece solo al sistema`() {
        val info = context.packageManager.resolveContentProvider(authority, 0)
        assertNotNull(info)
        assertEquals(HomeDocumentsProvider::class.java.name, info!!.name)
        assertEquals(android.Manifest.permission.MANAGE_DOCUMENTS, info.readPermission)
        assertEquals(android.Manifest.permission.MANAGE_DOCUMENTS, info.writePermission)
        assertTrue(info.grantUriPermissions)
    }

    @Test fun `la raiz aparece aunque no se haya abierto ninguna shell`() {
        home.deleteRecursively()
        provider.queryRoots(null).use {
            assertEquals(1, it.count)
            it.moveToFirst()
            assertEquals("~", it.getString(it.getColumnIndexOrThrow(Root.COLUMN_DOCUMENT_ID)))
            assertEquals("Terxminator", it.getString(it.getColumnIndexOrThrow(Root.COLUMN_TITLE)))
        }
        assertTrue(home.isDirectory)
    }

    @Test fun `muestra archivos y carpetas, y de los enlaces solo los de archivos de dentro`() {
        File(home, "notas").mkdir()
        File(home, "a.txt").writeText("hola")
        link("enlace.txt", File(home, "a.txt"))
        link("carpeta", File(home, "notas"))
        link("fuera", context.filesDir)
        link("roto", File(home, "nada"))
        val shown = tree().listFiles().associateBy { it.name }
        assertEquals(setOf("notas", "a.txt", "enlace.txt"), shown.keys)
        assertTrue(shown.getValue("notas").isDirectory)
        assertEquals("text/plain", shown.getValue("a.txt").type)
        assertEquals(4L, shown.getValue("enlace.txt").length())
    }

    @Test fun `una descarga de un servidor puede ir a la carpeta personal`() {
        File(home, "a.txt").writeText("original")
        val target = SafDirectory(tree(), resolver)
        target.createFile("a.txt").open().use { it.write("nuevo".toByteArray()) }
        target.directory("sub").createFile("b.txt").open().use { it.write("b".toByteArray()) }
        target.directory("sub").createFile("c").open().use { it.write("c".toByteArray()) }
        assertEquals("original", File(home, "a.txt").readText())
        assertEquals("nuevo", File(home, "a (1).txt").readText())
        assertEquals(listOf("b.txt", "c"), File(home, "sub").list()!!.sorted())
    }

    @Test fun `una subida a un servidor puede salir de la carpeta personal`() {
        File(home, "sub/mas").mkdirs()
        File(home, "sub/mas/ñ.txt").writeText("contenido")
        val source = SafSource(tree("~/sub"), resolver)
        assertEquals("sub", source.name)
        val file = source.children().single().children().single()
        assertEquals("ñ.txt", file.name)
        assertEquals("contenido", file.open().use { it.readBytes().decodeToString() })
    }

    @Test fun `renombrar y borrar no reemplazan ni siguen enlaces`() {
        File(home, "a.txt").writeText("a")
        File(home, "b.txt").writeText("b")
        assertThrows(FileNotFoundException::class.java) { provider.renameDocument("~/a.txt", "b.txt") }
        link("enlace.txt", File(home, "a.txt"))
        provider.deleteDocument("~/enlace.txt")
        assertEquals("a", File(home, "a.txt").readText())
        assertEquals("~/c.txt", provider.renameDocument("~/a.txt", "c.txt"))
        assertEquals(setOf("b.txt", "c.txt"), home.list()!!.toSet())
        assertThrows(FileNotFoundException::class.java) { provider.deleteDocument("~") }
    }

    @Test fun `no se sale de lo autorizado`() {
        File(home, "si").mkdir()
        File(home, "no").mkdir()
        File(home, "no/x").writeText("x")
        File(context.filesDir, "secreto").writeText("s")
        link("fuera", File(context.filesDir, "secreto"))

        assertTrue(provider.isChildDocument("~/si", "~/si/a/b"))
        for (id in listOf("~/no", "~/sin", "~/si/../no/x", "~/si/..", "~")) assertFalse(id, provider.isChildDocument("~/si", id))
        for (id in listOf("~/../secreto", "~/si/../no/x", "/etc/passwd", "~/fuera", "")) {
            assertThrows(id, FileNotFoundException::class.java) { provider.openDocument(id, "r", null) }
            assertThrows(id, FileNotFoundException::class.java) { provider.queryDocument(id, null) }
        }
        assertThrows(FileNotFoundException::class.java) { provider.createDocument("~/si", Document.MIME_TYPE_DIR, "../x") }
    }

    @Test fun `el selector de una sesion local no ofrece la carpeta personal`() {
        val extra = DocumentsContract.EXTRA_EXCLUDE_SELF
        assertTrue(PickFolder(excludeHome = true).createIntent(context, null).getBooleanExtra(extra, false))
        assertTrue(PickFiles(excludeHome = true).createIntent(context, arrayOf("*/*")).getBooleanExtra(extra, false))
        assertFalse(PickFolder(excludeHome = false).createIntent(context, null).getBooleanExtra(extra, true))
    }
}
