package dev.terxminator.app

import dev.terxminator.session.TerminalSession
import dev.terxminator.session.files
import dev.terxminator.session.local.LocalTransport
import dev.terxminator.ssh.EntryType
import dev.terxminator.ssh.FileAccess
import dev.terxminator.ssh.LocalDirectory
import dev.terxminator.ssh.LocalSource
import dev.terxminator.ssh.OnConflict
import dev.terxminator.ssh.RemoteEntry
import dev.terxminator.ssh.TransferProgress
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

data class Transfer(
    val id: Long,
    val sessionId: Long,
    /** Qué se transfiere, para la interfaz: «Descarga de fotos/». */
    val label: String,
    /** Carpeta de la sesión afectada: el destino de una subida, o la que contiene lo descargado. */
    val remoteDir: String,
    val status: Status,
) {
    sealed interface Status {
        data object Queued : Status
        data class Running(val file: String, val percent: Int?) : Status
        /** Parada antes de subir nada, hasta que el usuario decida con [TransferManager.resolve]. */
        data class Conflict(val paths: List<String>) : Status
        data class Done(val summary: String) : Status
        data class Failed(val message: String) : Status
        data object Cancelled : Status
    }

    val finished: Boolean get() = status is Status.Done || status is Status.Failed || status is Status.Cancelled
}

/**
 * Transferencias de archivos con alcance de proceso: siguen aunque se cierre la pantalla, mientras viva la
 * sesión. Una cada vez por sesión, en orden; si la sesión se cierra o reconecta, fallan y lo dicen.
 */
class TransferManager(private val scope: CoroutineScope) {
    private val nextId = AtomicLong(1)
    private val jobs = ConcurrentHashMap<Long, Job>()
    private val decisions = ConcurrentHashMap<Long, CompletableDeferred<OnConflict>>()
    private val sessionLocks = ConcurrentHashMap<Long, Mutex>()

    private val _transfers = MutableStateFlow<List<Transfer>>(emptyList())
    val transfers: StateFlow<List<Transfer>> = _transfers.asStateFlow()

    private val _finished = MutableSharedFlow<Transfer>(extraBufferCapacity = 16)

    /** Cada transferencia al terminar, con éxito o sin él. */
    val finished: SharedFlow<Transfer> = _finished.asSharedFlow()

    fun download(session: TerminalSession, entry: RemoteEntry, into: () -> LocalDirectory) {
        val name = if (entry.isDirectory) "${entry.name}/" else entry.name
        enqueue(session, "${session.wording.download} de $name", entry.path.substringBeforeLast('/', "/").ifEmpty { "/" }) {
            exclusive { access, progress ->
                val report = access.download(entry, withContext(Dispatchers.IO) { into() }, progress)
                val skipped = if (report.skipped.isEmpty()) "" else ". Omitidos: ${report.skipped.joinToString()}"
                "${session.wording.downloaded} ${report.files} archivos$skipped"
            }
        }
    }

    /**
     * [sources] se resuelve fuera del hilo principal: el proveedor de documentos puede tardar.
     * Si algo ya existe, pregunta antes de subir nada; mientras espera deja pasar a las siguientes.
     */
    fun upload(session: TerminalSession, label: String, remoteDir: String, sources: () -> List<LocalSource>) {
        enqueue(session, "${session.wording.upload} de $label", remoteDir) {
            var list = emptyList<LocalSource>()
            suspend fun send(access: FileAccess, onConflict: OnConflict, progress: (TransferProgress) -> Unit): String {
                val reports = list.map { access.upload(it, remoteDir, onConflict, progress) }
                val skipped = reports.sumOf { it.skipped.size }
                return "${session.wording.uploaded} ${reports.sumOf { it.files }} archivos" +
                    if (skipped == 0) "" else ". Omitidos $skipped que ya existían"
            }

            var conflicts = emptyList<String>()
            val summary = exclusive { access, progress ->
                list = withContext(Dispatchers.IO) { sources() }
                if (list.isEmpty()) throw IOException("No hay ningún archivo")
                conflicts = list.flatMap { access.conflicts(it, remoteDir) }
                if (conflicts.isEmpty()) send(access, OnConflict.FAIL, progress) else null
            }
            summary ?: run {
                val decision = askAbout(conflicts)
                exclusive { access, progress -> send(access, decision, progress) }
            }
        }
    }

    /** Respuesta a [Transfer.Status.Conflict]. Para no subir nada, [cancel]. */
    fun resolve(id: Long, onConflict: OnConflict) {
        decisions[id]?.complete(onConflict)
    }

    fun cancel(id: Long) {
        jobs[id]?.cancel()
    }

    /** Quita de la lista una transferencia terminada. */
    fun dismiss(id: Long) = _transfers.update { list -> list.filterNot { it.id == id && it.finished } }

    /** Al cerrar una sesión: sus transferencias ya no pueden continuar. */
    fun cancelSession(sessionId: Long) {
        _transfers.value.filter { it.sessionId == sessionId && !it.finished }.forEach { cancel(it.id) }
        sessionLocks.remove(sessionId)
    }

    @OptIn(DelicateCoroutinesApi::class) // ATOMIC
    private fun enqueue(
        session: TerminalSession,
        label: String,
        remoteDir: String,
        action: suspend Turn.() -> String,
    ) {
        val id = nextId.getAndIncrement()
        _transfers.update { it + Transfer(id, session.id, label, remoteDir, Transfer.Status.Queued) }
        val lock = sessionLocks.getOrPut(session.id) { Mutex() }
        // ATOMIC: si se cancela antes de empezar, aun así debe llegar a marcarse como cancelada.
        val job = scope.launch(start = CoroutineStart.ATOMIC) {
            val outcome = try {
                Transfer.Status.Done(Turn(id, session, lock).action())
            } catch (e: CancellationException) {
                Transfer.Status.Cancelled
            } catch (e: Exception) { // los proveedores SAF también lanzan SecurityException y similares
                Transfer.Status.Failed(e.message ?: e.javaClass.simpleName)
            }
            withContext(NonCancellable) {
                setStatus(id, outcome)
                _transfers.value.firstOrNull { it.id == id }?.let { _finished.emit(it) }
                Diagnostics.log("Transferencia $id ($label): $outcome")
            }
        }
        jobs[id] = job
        job.invokeOnCompletion { jobs.remove(id) } // al momento, si ya ha terminado
    }

    /** Lo que una transferencia en curso puede hacer con la sesión. */
    private inner class Turn(val id: Long, val session: TerminalSession, val lock: Mutex) {
        /** Espera su turno y ocupa la sesión mientras dura [block]. */
        suspend fun <T> exclusive(block: suspend (FileAccess, (TransferProgress) -> Unit) -> T): T = lock.withLock {
            setStatus(id, Transfer.Status.Running("", null))
            val files = session.files ?: throw IOException("Esta sesión no ofrece archivos")
            block(files.openFiles()) { setProgress(id, it) }
        }

        /** Fuera de turno: el usuario puede tardar en contestar. */
        suspend fun askAbout(paths: List<String>): OnConflict {
            val decision = CompletableDeferred<OnConflict>()
            decisions[id] = decision
            try {
                setStatus(id, Transfer.Status.Conflict(paths))
                return decision.await().also { setStatus(id, Transfer.Status.Queued) }
            } finally {
                decisions.remove(id)
            }
        }
    }

    @Volatile private var lastProgressAt = 0L

    /** Se llama por cada bloque copiado: limita las actualizaciones a unas diez por segundo. */
    private fun setProgress(id: Long, progress: TransferProgress) {
        val now = System.nanoTime()
        val complete = progress.fileBytes >= progress.fileSize
        if (!complete && now - lastProgressAt < 100_000_000) return
        lastProgressAt = now
        val percent = if (progress.fileSize > 0) (progress.fileBytes * 100 / progress.fileSize).toInt() else null
        setStatus(id, Transfer.Status.Running(progress.path.substringAfterLast('/'), percent))
    }

    private fun setStatus(id: Long, status: Transfer.Status) =
        _transfers.update { list -> list.map { if (it.id == id) it.copy(status = status) else it } }
}

/** En una sesión local no hay servidor: los archivos entran y salen de la carpeta personal. */
private enum class Wording(val upload: String, val uploaded: String, val download: String, val downloaded: String) {
    REMOTE("Subida", "Subidos", "Descarga", "Descargados"),
    LOCAL("Importación", "Importados", "Exportación", "Exportados"),
}

private val TerminalSession.wording get() = if (isLocal) Wording.LOCAL else Wording.REMOTE

val TerminalSession.isLocal get() = transport is LocalTransport

private val RemoteEntry.isDirectory get() = type == EntryType.DIRECTORY
