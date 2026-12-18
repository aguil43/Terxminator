package dev.terxminator.app

import android.app.Application
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import dev.terxminator.app.ui.ProfileForm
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

    // --- Formulario de perfil -------------------------------------------------------------

    /** Sobrevive al giro de la pantalla con lo escrito, contraseñas incluidas, solo en memoria. */
    var profileForm by mutableStateOf<ProfileForm?>(null)
        private set

    /** profile = null: perfil nuevo. */
    fun editProfile(profile: SshProfile?) {
        profileForm = ProfileForm(profile)
    }

    fun closeProfileForm() {
        profileForm?.clearSecrets()
        profileForm = null
    }

    override fun onCleared() {
        profileForm?.clearSecrets()
    }

    // --- SFTP -------------------------------------------------------------------------------

    val transfers = app.transfers.transfers

    init {
        // Al terminar una transferencia: refrescar la carpeta si está a la vista y avisar del resultado.
        viewModelScope.launch {
            app.transfers.finished.collect { transfer ->
                val state = _files.value
                val session = sessions.value.firstOrNull { it.id == transfer.sessionId }
                if (session != null && state?.sessionId == transfer.sessionId && state.path == transfer.remoteDir) {
                    files(session, "Actualizando…") { null }
                }
                when (val status = transfer.status) {
                    is Transfer.Status.Done -> _message.value = status.summary
                    is Transfer.Status.Failed -> _message.value = "${transfer.label}: ${status.message}"
                    else -> Unit
                }
            }
        }
    }

    fun showFiles(session: TerminalSession) = files(session, "Abriendo…") { it.home() }

    fun hideFiles() {
        filesJob?.cancel()
        _files.value = null
    }

    fun browse(session: TerminalSession, path: String) = files(session, "Cargando…") { it.resolve(path) }

    fun delete(session: TerminalSession, entry: RemoteEntry) =
        files(session, "Borrando ${entry.name}…") { it.delete(entry); null }

    fun download(session: TerminalSession, entry: RemoteEntry, destination: Uri) =
        app.transfers.download(session, entry) {
            SafDirectory(DocumentFile.fromTreeUri(app, destination) ?: throw IOException("Destino no válido"), resolver)
        }

    fun uploadFiles(session: TerminalSession, uris: List<Uri>) = upload(session, "${uris.size} archivos") {
        uris.mapNotNull { DocumentFile.fromSingleUri(app, it) }.map { SafSource(it, resolver) }
    }

    fun uploadTree(session: TerminalSession, uri: Uri) = upload(session, "una carpeta") {
        listOfNotNull(DocumentFile.fromTreeUri(app, uri)).map { SafSource(it, resolver) }
    }

    fun cancelTransfer(id: Long) = app.transfers.cancel(id)

    fun dismissTransfer(id: Long) = app.transfers.dismiss(id)

    private fun upload(session: TerminalSession, label: String, sources: () -> List<LocalSource>) {
        val target = _files.value?.takeIf { it.sessionId == session.id }?.path ?: return
        app.transfers.upload(session, label, target, sources)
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
