package dev.terxminator.app

import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.provider.DocumentsContract.Root
import android.provider.DocumentsProvider
import android.webkit.MimeTypeMap
import dev.terxminator.session.local.HomeFiles
import dev.terxminator.ssh.EntryType
import dev.terxminator.ssh.FileAccess
import dev.terxminator.ssh.RemoteEntry
import kotlinx.coroutines.runBlocking
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException

/** Carpeta personal de la shell local; se borra al desinstalar la app. */
fun homeDirectory(context: Context) = File(context.filesDir, "home")

/**
 * Muestra la carpeta personal en el selector de archivos de Android. Otra app solo llega a lo que el
 * usuario elija en él. El identificador de cada documento es su ruta en [HomeFiles].
 */
class HomeDocumentsProvider : DocumentsProvider() {
    private val files by lazy { HomeFiles(homeDirectory(requireNotNull(context))) }

    override fun onCreate() = true

    override fun queryRoots(projection: Array<out String>?): Cursor = answering {
        files.home() // la crea si aún no se ha abierto ninguna shell
        MatrixCursor(projection ?: ROOT_COLUMNS).apply {
            newRow()
                .add(Root.COLUMN_ROOT_ID, HomeFiles.HOME)
                .add(Root.COLUMN_DOCUMENT_ID, HomeFiles.HOME)
                .add(Root.COLUMN_TITLE, context?.getString(R.string.app_name))
                .add(Root.COLUMN_SUMMARY, "Carpeta personal (~)")
                .add(Root.COLUMN_ICON, R.drawable.ic_terminal)
                .add(Root.COLUMN_MIME_TYPES, "*/*")
                .add(Root.COLUMN_FLAGS, Root.FLAG_LOCAL_ONLY or Root.FLAG_SUPPORTS_CREATE or Root.FLAG_SUPPORTS_IS_CHILD)
        }
    }

    override fun queryDocument(documentId: String, projection: Array<out String>?): Cursor = answering {
        MatrixCursor(projection ?: DOCUMENT_COLUMNS).apply { addDocument(find(documentId)) }
    }

    override fun queryChildDocuments(parentDocumentId: String, projection: Array<out String>?, sortOrder: String?): Cursor =
        answering {
            MatrixCursor(projection ?: DOCUMENT_COLUMNS).apply {
                files.list(checked(parentDocumentId)).mapNotNull { files.document(it.path) }.forEach { addDocument(it) }
                setNotificationUri(requireNotNull(context).contentResolver, childrenUri(parentDocumentId))
            }
        }

    /** Autoriza el acceso a todo lo que hay dentro de una carpeta elegida. */
    override fun isChildDocument(parentDocumentId: String, documentId: String): Boolean =
        isPlain(documentId) && (documentId == parentDocumentId || documentId.startsWith("$parentDocumentId/"))

    override fun openDocument(documentId: String, mode: String, signal: CancellationSignal?): ParcelFileDescriptor = answering {
        val file = files.locate(checked(documentId))
        if (file.isDirectory) throw FileNotFoundException("Es una carpeta: $documentId")
        ParcelFileDescriptor.open(file, ParcelFileDescriptor.parseMode(mode))
    }

    /** Si el nombre está ocupado crea «nombre (1)», como el almacenamiento de Android. */
    override fun createDocument(parentDocumentId: String, mimeType: String, displayName: String): String = answering {
        val path = files.createFree(checked(parentDocumentId), displayName, directory = mimeType == Document.MIME_TYPE_DIR)
        changed(parentDocumentId)
        path
    }

    override fun renameDocument(documentId: String, displayName: String): String = answering {
        files.rename(find(documentId), displayName)
        val parent = documentId.substringBeforeLast('/')
        revokeDocumentPermission(documentId)
        changed(parent)
        FileAccess.join(parent, displayName)
    }

    override fun deleteDocument(documentId: String) = answering {
        if (documentId == HomeFiles.HOME) throw FileNotFoundException("No se puede borrar la carpeta personal")
        files.delete(find(documentId))
        revokeDocumentPermission(documentId)
        changed(documentId.substringBeforeLast('/'))
    }

    private suspend fun find(documentId: String): RemoteEntry =
        files.document(checked(documentId)) ?: throw FileNotFoundException("No existe: $documentId")

    /** Un `..` dentro del identificador saldría de la carpeta que el usuario autorizó. */
    private fun checked(documentId: String): String =
        if (isPlain(documentId)) documentId else throw FileNotFoundException("Documento no válido: $documentId")

    private fun isPlain(documentId: String) = documentId.split('/').none { it.isEmpty() || it == "." || it == ".." }

    private fun MatrixCursor.addDocument(entry: RemoteEntry) {
        val directory = entry.type == EntryType.DIRECTORY
        var flags = if (directory) Document.FLAG_DIR_SUPPORTS_CREATE else Document.FLAG_SUPPORTS_WRITE
        if (entry.path != HomeFiles.HOME) flags = flags or Document.FLAG_SUPPORTS_DELETE or Document.FLAG_SUPPORTS_RENAME
        newRow()
            .add(Document.COLUMN_DOCUMENT_ID, entry.path)
            .add(Document.COLUMN_DISPLAY_NAME, entry.name)
            .add(Document.COLUMN_MIME_TYPE, if (directory) Document.MIME_TYPE_DIR else mimeType(entry.name))
            .add(Document.COLUMN_SIZE, if (directory) null else entry.size)
            .add(Document.COLUMN_LAST_MODIFIED, entry.modifiedEpochSeconds * 1000)
            .add(Document.COLUMN_FLAGS, flags)
    }

    private fun mimeType(name: String): String =
        MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.', "").lowercase())
            ?: "application/octet-stream"

    private fun childrenUri(documentId: String): Uri =
        DocumentsContract.buildChildDocumentsUri(authority(requireNotNull(context)), documentId)

    private fun changed(documentId: String) =
        requireNotNull(context).contentResolver.notifyChange(childrenUri(documentId), null)

    /**
     * Android llama desde sus hilos de binder y espera la respuesta: bloquear aquí es lo correcto (la API es
     * síncrona). Desde la propia app se llamaría en el hilo de quien abre el archivo, y todos lo hacen en
     * Dispatchers.IO. De los errores, Android solo entiende FileNotFoundException.
     */
    private fun <T> answering(block: suspend () -> T): T = try {
        runBlocking { block() }
    } catch (e: FileNotFoundException) {
        throw e
    } catch (e: IOException) {
        throw FileNotFoundException(e.message).apply { initCause(e) }
    }

    companion object {
        /** La misma que en el manifiesto. */
        fun authority(context: Context) = "${context.packageName}.home"

        private val ROOT_COLUMNS = arrayOf(
            Root.COLUMN_ROOT_ID, Root.COLUMN_DOCUMENT_ID, Root.COLUMN_TITLE, Root.COLUMN_SUMMARY,
            Root.COLUMN_ICON, Root.COLUMN_MIME_TYPES, Root.COLUMN_FLAGS,
        )
        private val DOCUMENT_COLUMNS = arrayOf(
            Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE,
            Document.COLUMN_SIZE, Document.COLUMN_LAST_MODIFIED, Document.COLUMN_FLAGS,
        )
    }
}
