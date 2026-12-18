package dev.terxminator.app

import android.app.Application
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import dev.terxminator.session.TerminalSession
import dev.terxminator.session.ssh.files
import dev.terxminator.ssh.LocalSource
import dev.terxminator.ssh.RemoteEntry
import dev.terxminator.ssh.SftpSession
import dev.terxminator.ssh.SshProfile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException

data class FilesState(
    val sessionId: Long,
    val path: String = "",
    val entries: List<RemoteEntry> = emptyList(),
    val busy: String? = null,
)

class AppViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as TerxApp
    private val resolver = application.contentResolver

    val sessions = app.sessions.sessions
    val profiles = app.data.profiles.profiles.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val keys = app.data.keys.keys.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    private val _selected = MutableStateFlow<Long?>(null)
    val selected: StateFlow<Long?> = _selected.asStateFlow()

    private val _files = MutableStateFlow<FilesState?>(null)
    val files: StateFlow<FilesState?> = _files.asStateFlow()

    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message.asStateFlow()

    private var filesJob: Job? = null

    fun dismissMessage() { _message.value = null }

    fun select(id: Long) {
        if (_selected.value != id) hideFiles()
        _selected.value = id
    }

    fun open(profile: SshProfile) = select(app.openSession(profile).id)

    fun close(session: TerminalSession) {
        if (_selected.value == session.id) {
            hideFiles()
            _selected.value = null
        }
        app.sessions.close(session.id)
    }

    fun save(profile: SshProfile, password: CharArray?) = launchReporting {
        try {
            app.data.profiles.save(profile, password)
        } finally {
            password?.fill('\u0000')
        }
    }

    fun delete(profile: SshProfile) = launchReporting { app.data.profiles.delete(profile.id) }

    fun importKey(uri: Uri, passphrase: CharArray?) = launchReporting {
        withContext(Dispatchers.IO) {
            val label = DocumentFile.fromSingleUri(app, uri)?.name ?: "llave"
            val pem = resolver.openInputStream(uri)?.use { it.readBytes() }
                ?: throw IOException("No se pudo leer la llave")
            app.data.keys.import(label, pem, passphrase)
        }
    }

    fun run(action: suspend () -> Unit) = launchReporting { action() }

    // --- SFTP -------------------------------------------------------------------------------

    fun showFiles(session: TerminalSession) = files(session, "Abriendo…") { it.home() }

    fun hideFiles() {
        filesJob?.cancel()
        _files.value = null
    }

    fun browse(session: TerminalSession, path: String) = files(session, "Cargando…") { it.resolve(path) }

    fun delete(session: TerminalSession, entry: RemoteEntry) =
        files(session, "Borrando ${entry.name}…") { it.delete(entry); null }

    fun download(session: TerminalSession, entry: RemoteEntry, destination: Uri) =
        files(session, "Descargando ${entry.name}…") { sftp ->
            val dir = DocumentFile.fromTreeUri(app, destination) ?: throw IOException("Destino no válido")
            val report = sftp.download(entry, SafDirectory(dir, resolver)) { showProgress(it.path, it.fileBytes, it.fileSize) }
            val skipped = if (report.skipped.isEmpty()) "" else ". Omitidos: ${report.skipped.joinToString()}"
            _message.value = "Descargados ${report.files} archivos$skipped"
            null
        }

    fun uploadFiles(session: TerminalSession, uris: List<Uri>) =
        upload(session) { uris.mapNotNull { DocumentFile.fromSingleUri(app, it) }.map { SafSource(it, resolver) } }

    fun uploadTree(session: TerminalSession, uri: Uri) =
        upload(session) { listOfNotNull(DocumentFile.fromTreeUri(app, uri)).map { SafSource(it, resolver) } }

    private fun upload(session: TerminalSession, sources: () -> List<LocalSource>) {
        val target = _files.value?.path ?: return
        files(session, "Subiendo…") { sftp ->
            withContext(Dispatchers.IO) { sources() }.forEach { source ->
                sftp.upload(source, target) { showProgress(it.path, it.fileBytes, it.fileSize) }
            }
            null
        }
    }

    private fun showProgress(path: String, done: Long, total: Long) {
        val percent = if (total > 0) " ${done * 100 / total} %" else ""
        _files.update { it?.copy(busy = path.substringAfterLast('/') + percent) }
    }

    /** Una operación cada vez. [action] devuelve la ruta que mostrar, o null para seguir en la actual. */
    private fun files(session: TerminalSession, label: String, action: suspend (SftpSession) -> String?) {
        val current = _files.value?.takeIf { it.sessionId == session.id } ?: FilesState(session.id)
        if (current.busy != null) return
        _files.value = current.copy(busy = label)
        filesJob = launchReporting {
            var path = current.path
            try {
                val sftp = (session.files ?: throw IOException("Esta sesión no ofrece archivos")).sftp()
                try {
                    path = action(sftp) ?: path
                } finally {
                    // También tras un fallo: la operación pudo completarse a medias.
                    if (path.isNotEmpty()) {
                        val entries = sftp.list(path)
                        _files.update { it?.copy(path = path, entries = entries) }
                    }
                }
            } finally {
                _files.update { if (it?.sessionId == session.id) it.copy(busy = null) else it }
            }
        }
    }

    private fun launchReporting(block: suspend () -> Unit): Job = viewModelScope.launch {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) { // los proveedores SAF también lanzan SecurityException y similares
            _message.value = e.message ?: e.javaClass.simpleName
        }
    }
}
