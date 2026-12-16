package dev.terxminator.session

import dev.terxminator.ssh.HostKeyStore
import dev.terxminator.ssh.LinkState
import dev.terxminator.ssh.SftpSession
import dev.terxminator.ssh.SshConnection
import dev.terxminator.ssh.SshConnector
import dev.terxminator.ssh.SshCredentials
import dev.terxminator.ssh.SshFailure
import dev.terxminator.ssh.SshLink
import dev.terxminator.ssh.SshProfile
import dev.terxminator.ssh.TermSize
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.SendChannel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException

/** Emulador de una sesión. Lo crea la app; vive con la sesión, no con la pantalla que lo dibuja. */
interface TerminalBackend {
    fun feed(data: ByteArray)
    fun close()
}

fun interface TerminalBackendFactory {
    /** [onInput] y [onResize] se pueden llamar desde cualquier hilo y no bloquean. */
    fun create(onInput: (ByteArray) -> Unit, onResize: (TermSize) -> Unit): TerminalBackend
}

sealed interface SessionState {
    data object Connecting : SessionState
    data object Online : SessionState
    data class Reconnecting(val attempt: Int, val delayMs: Long, val cause: String) : SessionState
    data class Failed(val failure: SshFailure) : SessionState
    data class Ended(val exitStatus: Int?) : SessionState
}

class TerminalSession internal constructor(
    val id: Long,
    val profile: SshProfile,
    connector: SshConnector,
    private val hostKeys: HostKeyStore,
    credentials: suspend () -> SshCredentials,
    backendFactory: TerminalBackendFactory,
    parentScope: CoroutineScope,
) {
    private val scope =
        CoroutineScope(parentScope.coroutineContext + SupervisorJob(parentScope.coroutineContext.job))
    private val link = SshLink(connector, profile, credentials, scope)
    private val size = MutableStateFlow(TermSize(80, 24))

    /** Solo existe con la shell abierta: lo tecleado sin conexión se descarta, no se ejecuta después. */
    @Volatile private var input: SendChannel<ByteArray>? = null

    private val _state = MutableStateFlow<SessionState>(SessionState.Connecting)
    val state: StateFlow<SessionState> = _state.asStateFlow()

    val backend: TerminalBackend = backendFactory.create(
        onInput = { input?.trySend(it) },
        onResize = { size.value = it },
    )

    init {
        scope.launch { link.state.collectLatest(::onLinkState) }
        link.start()
    }

    /** Reintenta tras un fallo o tras terminar la shell. */
    fun reconnect() = link.start()

    fun onNetworkAvailable() = link.retryNow()

    suspend fun trustHostKey(failure: SshFailure.HostKeyUnknown) {
        hostKeys.trust(failure.key)
        link.start()
    }

    /** Tras un cambio de clave: olvida la anterior y vuelve a pedir confirmación de la huella. */
    suspend fun forgetHostKey() {
        hostKeys.forget(profile.host, profile.port)
        link.start()
    }

    /** SFTP sobre la conexión actual. No conservar la instancia: caduca al reconectar. */
    suspend fun sftp(): SftpSession {
        val connected = link.state.value as? LinkState.Connected
            ?: throw IOException("La sesión no está conectada")
        return connected.connection.sftp()
    }

    internal suspend fun close() = withContext(NonCancellable) {
        link.close()
        scope.coroutineContext.job.cancelAndJoin()
        backend.close() // después de parar la lectura: el emulador no admite datos una vez cerrado
    }

    private suspend fun onLinkState(linkState: LinkState) {
        when (linkState) {
            LinkState.Closed -> Unit // inicial, o consecuencia de Ended
            LinkState.Connecting ->
                if (_state.value !is SessionState.Reconnecting) _state.value = SessionState.Connecting
            is LinkState.WaitingToRetry ->
                _state.value = SessionState.Reconnecting(linkState.attempt, linkState.delayMs, linkState.cause)
            is LinkState.Failed -> _state.value = SessionState.Failed(linkState.failure)
            is LinkState.Connected -> runShell(linkState.connection)
        }
    }

    private suspend fun runShell(connection: SshConnection) {
        val outcome = try {
            val exitStatus = serveShell(connection)
            if (exitStatus == null && !connection.isConnected) return // corte, no un `exit`
            SessionState.Ended(exitStatus)
        } catch (e: IOException) {
            // Si cayó el transporte, SshLink lo detecta y decide; aquí solo los fallos del canal.
            if (!connection.isConnected) return
            SessionState.Failed(e as? SshFailure ?: SshFailure.Unexpected(e))
        }
        _state.value = outcome
        scope.launch { link.close() }
    }

    private suspend fun serveShell(connection: SshConnection): Int? = coroutineScope {
        val shell = connection.openShell(size.value)
        val keys = Channel<ByteArray>(Channel.UNLIMITED)
        try {
            profile.startupCommand?.takeIf { it.isNotBlank() }?.let { keys.trySend("$it\r".toByteArray()) }
            input = keys
            _state.value = SessionState.Online
            // Un único escritor conserva el orden de las pulsaciones.
            val writer = launch { for (data in keys) shell.write(data) }
            val resizer = launch { size.collect { shell.resize(it) } }
            shell.pump(backend::feed).also {
                writer.cancel()
                resizer.cancel()
            }
        } finally {
            input = null
            keys.close()
            shell.close()
        }
    }
}
