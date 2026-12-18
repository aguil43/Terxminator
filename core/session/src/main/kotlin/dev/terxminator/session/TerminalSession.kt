package dev.terxminator.session

import dev.terxminator.ssh.TermSize
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.FlowPreview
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
import kotlinx.coroutines.flow.debounce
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

    /** Necesita al usuario. [cause] puede ser propio del transporte, p. ej. una clave de host SSH. */
    data class Failed(val cause: Throwable) : SessionState {
        val message: String get() = cause.message ?: cause.javaClass.simpleName
    }

    data class Ended(val exitStatus: Int?) : SessionState
}

/** Una shell con su emulador, sobre cualquier [TerminalTransport]. */
class TerminalSession internal constructor(
    val id: Long,
    transportFactory: TransportFactory,
    backendFactory: TerminalBackendFactory,
    parentScope: CoroutineScope,
) {
    private val scope =
        CoroutineScope(parentScope.coroutineContext + SupervisorJob(parentScope.coroutineContext.job))

    /** Para consultar lo propio de cada transporte; ver el paquete `ssh`. */
    val transport: TerminalTransport = transportFactory.create(scope)
    val title: String get() = transport.title
    val subtitle: String get() = transport.subtitle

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
        scope.launch { transport.state.collectLatest(::onTransportState) }
        transport.start()
    }

    /** Reintenta tras un fallo o tras terminar la shell. */
    fun reconnect() = transport.start()

    fun onNetworkAvailable() = transport.retryNow()

    internal suspend fun close() = withContext(NonCancellable) {
        transport.close()
        scope.coroutineContext.job.cancelAndJoin()
        backend.close() // después de parar la lectura: el emulador no admite datos una vez cerrado
    }

    private suspend fun onTransportState(transportState: TransportState) {
        when (transportState) {
            TransportState.Idle -> Unit // inicial, o consecuencia de Ended
            TransportState.Connecting ->
                if (_state.value !is SessionState.Reconnecting) _state.value = SessionState.Connecting
            is TransportState.WaitingToRetry -> _state.value =
                SessionState.Reconnecting(transportState.attempt, transportState.delayMs, transportState.cause)
            is TransportState.Failed -> _state.value = SessionState.Failed(transportState.cause)
            is TransportState.Ready -> runShell(transportState.endpoint)
        }
    }

    private suspend fun runShell(endpoint: TerminalEndpoint) {
        val outcome = try {
            val exitStatus = serveShell(endpoint)
            if (exitStatus == null && !endpoint.isAlive) return // corte, no un `exit`
            SessionState.Ended(exitStatus)
        } catch (e: IOException) {
            // Si cayó el transporte, él lo detecta y decide; aquí solo los fallos del canal.
            if (!endpoint.isAlive) return
            SessionState.Failed(e)
        }
        _state.value = outcome
        scope.launch { transport.close() }
    }

    /**
     * Agrupa los cambios seguidos (animación del teclado, giro): cada uno hace redibujar toda la
     * pantalla a programas como Neovim. No repite el tamaño que el servidor ya tiene.
     */
    @OptIn(FlowPreview::class) // debounce
    private suspend fun forwardResizes(channel: TerminalChannel, openedWith: TermSize) {
        var sent = openedWith
        size.debounce(RESIZE_SETTLE_MS).collect {
            if (it != sent) {
                channel.resize(it)
                sent = it
            }
        }
    }

    private suspend fun serveShell(endpoint: TerminalEndpoint): Int? = coroutineScope {
        val openedWith = size.value
        val channel = endpoint.openChannel(openedWith)
        val keys = Channel<ByteArray>(Channel.UNLIMITED)
        try {
            transport.startupCommand?.takeIf { it.isNotBlank() }?.let { keys.trySend("$it\r".toByteArray()) }
            input = keys
            _state.value = SessionState.Online
            // Un único escritor conserva el orden de las pulsaciones.
            val writer = launch { for (data in keys) channel.write(data) }
            val resizer = launch { forwardResizes(channel, openedWith) }
            channel.pump(backend::feed).also {
                writer.cancel()
                resizer.cancel()
            }
        } finally {
            input = null
            keys.close()
            channel.close()
        }
    }

    private companion object { const val RESIZE_SETTLE_MS = 100L }
}
