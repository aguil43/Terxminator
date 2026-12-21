package dev.terxminator.app

import android.app.Application
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import androidx.documentfile.provider.DocumentFile
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.edit
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import dev.terxminator.app.ui.KeysForm
import dev.terxminator.app.ui.ProfileForm
import dev.terxminator.data.ImportMode
import dev.terxminator.data.StoredKey
import dev.terxminator.session.TerminalSession
import dev.terxminator.session.PastePlan
import dev.terxminator.session.planPaste
import dev.terxminator.session.ssh.SshTransport
import dev.terxminator.session.files
import dev.terxminator.ssh.FileAccess
import dev.terxminator.ssh.LocalSource
import dev.terxminator.ssh.OnConflict
import dev.terxminator.ssh.RemoteEntry
import dev.terxminator.ssh.SshProfile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.connectbot.terminal.SelectionController
import java.io.File
import java.io.IOException

/** Pasos de exportar o importar una copia de seguridad. */
sealed interface BackupStep {
    /** Se eligió dónde guardarla; falta la contraseña. */
    data class AskExport(val uri: Uri) : BackupStep

    data class AskImport(val uri: Uri) : BackupStep

    data class Running(val label: String) : BackupStep
}

/** Varias líneas que se ejecutarían una a una: se pegan solo si el usuario lo confirma. */
data class PendingPaste(val sessionId: Long, val text: String, val lines: Int)

data class FilesState(
    val sessionId: Long,
    val path: String = "",
    val entries: List<RemoteEntry> = emptyList(),
    val busy: String? = null,
)

class AppViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as TerxApp
    private val resolver = application.contentResolver
    private val prefs = application.getSharedPreferences("terminal", Context.MODE_PRIVATE)

    /** Con un teclado físico conectado, no abrir solo el de pantalla. */
    var avoidScreenKeyboard by mutableStateOf(prefs.getBoolean(AVOID_SCREEN_KEYBOARD, true))
        private set

    fun changeAvoidScreenKeyboard(value: Boolean) {
        avoidScreenKeyboard = value
        prefs.edit { putBoolean(AVOID_SCREEN_KEYBOARD, value) }
    }

    val sessions = app.sessions.sessions
    val profiles = app.data.profiles.profiles.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val keys = app.data.keys.keys.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val workspace = app.workspace

    /** Contenido de las ventanas de archivos, por sesión. */
    private val _files = MutableStateFlow<Map<Long, FilesState>>(emptyMap())
    val files: StateFlow<Map<Long, FilesState>> = _files.asStateFlow()

    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message.asStateFlow()

    private val filesJobs = mutableMapOf<Long, Job>()

    fun dismissMessage() { _message.value = null }

    /** Trae al frente la ventana del terminal de la sesión. */
    fun select(id: Long) = workspace.open(WindowContent.Terminal(id))

    fun open(profile: SshProfile) { app.openSession(profile) }

    fun openLocal() { app.openLocalSession() }

    /**
     * Terminal nuevo sin elegir nada: otro del mismo perfil si la ventana enfocada es de SSH; si no,
     * una shell de la tablet.
     */
    fun openDefaultTerminal() {
        val focusedSession = workspace.layout.value.focused?.content?.sessionId
        val focused = sessions.value.firstOrNull { it.id == focusedSession }?.transport as? SshTransport
        // El guardado, por si se ha editado desde que se abrió esa ventana.
        val profile = profiles.value.firstOrNull { it.id == focused?.profile?.id }
        if (profile != null) open(profile) else openLocal()
    }

    /** Al cerrarse la sesión, TerxApp cierra sus ventanas. */
    fun close(session: TerminalSession) {
        forgetFiles(session.id)
        app.sessions.close(session.id)
    }

    /** Cerrar un terminal termina su sesión; cerrar los archivos, no. */
    fun closeWindow(window: WindowState, session: TerminalSession) = when (window.content) {
        is WindowContent.Terminal -> close(session)
        is WindowContent.Files -> {
            forgetFiles(session.id)
            workspace.close(window.id)
        }
    }

    fun closeFocusedWindow() {
        val window = workspace.layout.value.focused ?: return
        val session = sessions.value.firstOrNull { it.id == window.content.sessionId } ?: return
        closeWindow(window, session)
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

    /** [passphrase] = null: quitarla. */
    fun changePassphrase(key: StoredKey, passphrase: CharArray?) = launchReporting {
        try {
            app.data.keys.changePassphrase(key.id, passphrase)
            _message.value = if (passphrase == null) "${key.label}: passphrase quitada" else "${key.label}: passphrase cambiada"
        } finally {
            passphrase?.fill('\u0000')
        }
    }

    fun deleteKey(key: StoredKey) = launchReporting { app.data.keys.delete(key.id) }

    fun run(action: suspend () -> Unit) = launchReporting { action() }

    // --- Copiar y pegar ------------------------------------------------------------------------

    private val clipboard = application.getSystemService(ClipboardManager::class.java)

    /** La selección de cada terminal, que termlib entrega al mostrarlo. */
    private val selections = mutableMapOf<Long, SelectionController>()

    fun selectionAvailable(sessionId: Long, controller: SelectionController) {
        selections[sessionId] = controller
    }

    fun selectionGone(sessionId: Long) {
        selections.remove(sessionId)
    }

    var pendingPaste by mutableStateOf<PendingPaste?>(null)
        private set

    /** La sesión del terminal enfocado; null si la ventana enfocada es de archivos. */
    private fun focusedTerminal(): TerminalSession? {
        val window = workspace.layout.value.focused?.takeIf { it.content is WindowContent.Terminal } ?: return null
        return sessions.value.firstOrNull { it.id == window.content.sessionId }
    }

    /** Copia la selección del terminal enfocado. Devuelve el texto copiado, o null si no había. */
    fun copyFocused(): String? {
        val session = focusedTerminal() ?: return null
        val controller = selections[session.id]?.takeIf { it.isSelectionActive } ?: return null
        return controller.copySelection().ifEmpty { null }
    }

    /** Esc del teclado físico al terminal enfocado (ver [EscapeKey]). false si no hay terminal enfocado. */
    fun escapeFocused(modifiers: Int): Boolean {
        val backend = focusedTerminal()?.backend as? TermlibBackend ?: return false
        backend.escape(modifiers)
        return true
    }

    fun pasteFocused() {
        focusedTerminal()?.let(::pasteClipboard)
    }

    fun pasteClipboard(session: TerminalSession) {
        val text = clipboard.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(app)?.toString()
        if (text.isNullOrEmpty()) {
            _message.value = "El portapapeles está vacío"
            return
        }
        paste(session, text)
    }

    /** Sin protección (modo 2004), cada línea se ejecuta al llegar: con varias, se pregunta antes. */
    fun paste(session: TerminalSession, text: String) {
        val backend = session.backend as? TermlibBackend ?: return
        when (val plan = planPaste(text, backend.modes.bracketedPaste)) {
            is PastePlan.Send -> backend.paste(plan.text)
            is PastePlan.Confirm -> pendingPaste = PendingPaste(session.id, plan.text, plan.lines)
            null -> Unit
        }
    }

    fun confirmPaste() {
        val pending = pendingPaste ?: return
        pendingPaste = null
        (sessions.value.firstOrNull { it.id == pending.sessionId }?.backend as? TermlibBackend)?.paste(pending.text)
    }

    fun cancelPaste() { pendingPaste = null }

    // --- Copia de seguridad ---------------------------------------------------------------------

    var backup by mutableStateOf<BackupStep?>(null)
        private set

    /** Bytes de archivos procesados por la copia en curso. */
    private val _backupBytes = MutableStateFlow(0L)
    val backupBytes: StateFlow<Long> = _backupBytes.asStateFlow()

    private var backupJob: Job? = null

    fun exportTo(uri: Uri) {
        // El selector no debería ofrecerla (SaveBackup), pero no todos respetan EXTRA_EXCLUDE_SELF.
        if (uri.authority == HomeDocumentsProvider.authority(app)) {
            deleteDocument(uri)
            _message.value = "La copia no puede guardarse dentro de la carpeta personal, que va en ella. Elige otra carpeta"
            return
        }
        backup = BackupStep.AskExport(uri)
    }

    fun importFrom(uri: Uri) { backup = BackupStep.AskImport(uri) }

    fun startExport(uri: Uri, password: CharArray) = runBackup("Exportando", onCancel = { deleteDocument(uri) }) {
        try {
            val report = withContext(Dispatchers.IO) {
                (resolver.openOutputStream(uri, "wt") ?: throw IOException("No se pudo crear el archivo")).use { out ->
                    app.data.backup.export(out, password, homeDirectory(app), ::backupProgress)
                }
            }
            _message.value = "Copia guardada: ${count(report.profiles, "perfil", "perfiles")}, " +
                "${count(report.keys, "llave", "llaves")}, ${count(report.hosts, "host conocido", "hosts conocidos")} " +
                "y ${count(report.files, "archivo", "archivos")} de ~ (${megabytes(report.bytes)}).\n\n" +
                "Sin la contraseña no se puede abrir: guárdala bien."
        } catch (e: Exception) {
            deleteDocument(uri) // una copia a medias no sirve y podría confundirse con una buena
            throw e
        } finally {
            password.fill('\u0000')
        }
    }

    fun startImport(uri: Uri, password: CharArray, mode: ImportMode) = runBackup("Importando") {
        try {
            val report = withContext(Dispatchers.IO) {
                (resolver.openInputStream(uri) ?: throw IOException("No se pudo abrir el archivo")).use { input ->
                    app.data.backup.import(input, password, homeDirectory(app), File(app.filesDir, "restaurando"), mode, ::backupProgress)
                }
            }
            val profiles = buildList {
                if (report.profilesAdded > 0) add(count(report.profilesAdded, "perfil nuevo", "perfiles nuevos"))
                if (report.profilesReplaced > 0) add(count(report.profilesReplaced, "reemplazado", "reemplazados"))
                if (report.profilesSkipped > 0) add(count(report.profilesSkipped, "conservado", "conservados"))
            }.ifEmpty { listOf("ningún perfil") }
            val renamed = if (report.renamed > 0) {
                "\n\n${count(report.renamed, "elemento de ~ ya existía y se guardó", "elementos de ~ ya existían y se guardaron")} con otro nombre, p. ej. «nombre (1)»."
            } else {
                ""
            }
            _message.value = "Importado: ${profiles.joinToString()}; ${count(report.keysAdded, "llave nueva", "llaves nuevas")}, " +
                "${count(report.hostsAdded, "host conocido nuevo", "hosts conocidos nuevos")} y " +
                "${count(report.files, "archivo", "archivos")} de ~ (${megabytes(report.bytes)}).$renamed"
        } finally {
            password.fill('\u0000')
        }
    }

    fun cancelBackupStep() {
        // El selector ya creó el archivo, vacío: no debe quedar como si fuera una copia.
        (backup as? BackupStep.AskExport)?.let { viewModelScope.launch(Dispatchers.IO) { deleteDocument(it.uri) } }
        backup = null
    }

    fun cancelRunningBackup() {
        backupJob?.cancel()
    }

    private fun runBackup(label: String, onCancel: () -> Unit = {}, block: suspend () -> Unit) {
        if (backupJob?.isActive == true) return
        _backupBytes.value = 0
        backup = BackupStep.Running(label)
        backupJob = viewModelScope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                withContext(NonCancellable + Dispatchers.IO) { onCancel() }
                throw e
            } catch (e: Exception) {
                _message.value = e.message ?: e.javaClass.simpleName
            } finally {
                backup = null
            }
        }
    }

    /** Lo llama la copia desde su hilo; cancelar el trabajo la detiene en el siguiente bloque. */
    private fun backupProgress(bytes: Long) {
        backupJob?.ensureActive()
        _backupBytes.value = bytes
    }

    private fun deleteDocument(uri: Uri) {
        runCatching { DocumentsContract.deleteDocument(resolver, uri) }
    }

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

    /** Pantalla de llaves, si está abierta. */
    var keysForm by mutableStateOf<KeysForm?>(null)
        private set

    fun showKeys() { keysForm = KeysForm() }

    fun closeKeys() {
        keysForm?.stopChanging()
        keysForm = null
    }

    override fun onCleared() {
        profileForm?.clearSecrets()
        keysForm?.stopChanging()
    }

    // --- Archivos -------------------------------------------------------------------------------

    val transfers = app.transfers.transfers

    init {
        // Al terminar una transferencia: refrescar la carpeta si está a la vista y avisar del resultado.
        viewModelScope.launch {
            app.transfers.finished.collect { transfer ->
                val state = _files.value[transfer.sessionId]
                val session = sessions.value.firstOrNull { it.id == transfer.sessionId }
                if (session != null && state?.path == transfer.remoteDir) {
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

    /** Abre la ventana de archivos, que pide su contenido con [loadFiles]. */
    fun showFiles(session: TerminalSession) = workspace.open(WindowContent.Files(session.id))

    fun loadFiles(session: TerminalSession) = files(session, "Abriendo…") { it.home() }

    private fun forgetFiles(sessionId: Long) {
        filesJobs.remove(sessionId)?.cancel()
        _files.update { it - sessionId }
    }

    private fun updateFiles(sessionId: Long, change: (FilesState) -> FilesState) =
        _files.update { all -> all[sessionId]?.let { all + (sessionId to change(it)) } ?: all }

    fun browse(session: TerminalSession, path: String) = files(session, "Cargando…") { it.resolve(path) }

    fun delete(session: TerminalSession, entry: RemoteEntry) =
        files(session, "Borrando ${entry.name}…") { it.delete(entry); null }

    fun createDirectory(session: TerminalSession, dir: String, name: String) =
        files(session, "Creando $name…") { it.createDirectory(dir, name); null }

    fun rename(session: TerminalSession, entry: RemoteEntry, name: String) =
        files(session, "Renombrando ${entry.name}…") { it.rename(entry, name); null }

    fun download(session: TerminalSession, entry: RemoteEntry, destination: Uri) {
        if (copiesHomeOntoItself(session, listOf(destination))) return
        app.transfers.download(session, entry) {
            SafDirectory(DocumentFile.fromTreeUri(app, destination) ?: throw IOException("Destino no válido"), resolver)
        }
    }

    fun uploadFiles(session: TerminalSession, uris: List<Uri>) {
        if (copiesHomeOntoItself(session, uris)) return
        upload(session, "${uris.size} archivos") {
            uris.mapNotNull { DocumentFile.fromSingleUri(app, it) }.map { SafSource(it, resolver) }
        }
    }

    fun uploadTree(session: TerminalSession, uri: Uri) {
        if (copiesHomeOntoItself(session, listOf(uri))) return
        upload(session, "una carpeta") {
            listOfNotNull(DocumentFile.fromTreeUri(app, uri)).map { SafSource(it, resolver) }
        }
    }

    /** El selector no debería ofrecerla, pero no todos respetan [PickFiles] y [PickFolder]. */
    private fun copiesHomeOntoItself(session: TerminalSession, uris: List<Uri>): Boolean {
        val own = session.isLocal && uris.any { it.authority == HomeDocumentsProvider.authority(app) }
        if (own) _message.value = "Eso ya está en la carpeta personal. Para copiar dentro de ella, usa «cp» en el terminal"
        return own
    }

    fun cancelTransfer(id: Long) = app.transfers.cancel(id)

    fun resolveConflict(id: Long, onConflict: OnConflict) = app.transfers.resolve(id, onConflict)

    fun dismissTransfer(id: Long) = app.transfers.dismiss(id)

    private fun upload(session: TerminalSession, label: String, sources: () -> List<LocalSource>) {
        val target = _files.value[session.id]?.path ?: return
        app.transfers.upload(session, label, target, sources)
    }

    /** Una operación cada vez por sesión. [action] devuelve la ruta que mostrar, o null para seguir en la actual. */
    private fun files(session: TerminalSession, label: String, action: suspend (FileAccess) -> String?) {
        val current = _files.value[session.id] ?: FilesState(session.id)
        if (current.busy != null) return
        _files.update { it + (session.id to current.copy(busy = label)) }
        filesJobs[session.id] = launchReporting {
            var path = current.path
            try {
                val access = (session.files ?: throw IOException("Esta sesión no ofrece archivos")).openFiles()
                try {
                    path = action(access) ?: path
                } finally {
                    // También tras un fallo: la operación pudo completarse a medias.
                    if (path.isNotEmpty()) {
                        val entries = access.list(path)
                        updateFiles(session.id) { it.copy(path = path, entries = entries) }
                    }
                }
            } finally {
                updateFiles(session.id) { it.copy(busy = null) }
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

    private companion object {
        const val AVOID_SCREEN_KEYBOARD = "avoid_screen_keyboard"
    }
}

private fun count(n: Int, one: String, many: String) = if (n == 1) "1 $one" else "$n $many"

internal fun megabytes(bytes: Long): String = "%.1f MB".format(java.util.Locale("es"), bytes / 1_000_000.0)
