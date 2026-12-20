package dev.terxminator.ssh

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException

sealed interface LinkState {
    data object Connecting : LinkState
    data class Connected(val connection: SshConnection) : LinkState
    data class WaitingToRetry(val attempt: Int, val delayMs: Long, val cause: String) : LinkState
    data class Failed(val failure: SshFailure) : LinkState
    data object Closed : LinkState
}

data class ReconnectPolicy(
    val initialDelayMs: Long = 1_000,
    val maxDelayMs: Long = 30_000,
    /** Una conexión debe durar esto para reiniciar el contador; evita bucles si cae al instante. */
    val stableAfterMs: Long = 30_000,
) {
    fun delayFor(attempt: Int): Long =
        (initialDelayMs shl (attempt - 1).coerceIn(0, 20)).coerceAtMost(maxDelayMs)
}

/**
 * Mantiene viva la conexión de una sesión. Tras una conexión correcta, los cortes de red se reintentan
 * hasta que se cierre la sesión: no se sabe cuánto tardará en volver la red. Un fallo inicial, de
 * autenticación o de clave de host requiere al usuario.
 */
class SshLink(
    private val connector: SshConnector,
    private val profile: SshProfile,
    private val credentials: suspend () -> SshCredentials,
    private val scope: CoroutineScope,
    private val policy: ReconnectPolicy = ReconnectPolicy(),
) {
    private val _state = MutableStateFlow<LinkState>(LinkState.Closed)
    val state: StateFlow<LinkState> = _state.asStateFlow()

    private val wake = Channel<Unit>(Channel.CONFLATED)
    private var job: Job? = null
    @Volatile private var everConnected = false

    @Synchronized
    fun start() {
        // Al publicar un fallo la tarea aún no ha terminado, pero ya no hará nada más.
        if (job?.isActive == true && _state.value !is LinkState.Failed) return
        _state.value = LinkState.Connecting // ya: una segunda llamada no debe arrancar otra
        job = scope.launch { supervise() }
    }

    /** Adelanta el próximo reintento, p. ej. al recuperar la red. */
    fun retryNow() { wake.trySend(Unit) }

    suspend fun close() {
        synchronized(this) { job }?.cancelAndJoin()
        _state.value = LinkState.Closed
    }

    private suspend fun supervise() {
        var attempt = 0
        while (true) {
            _state.value = LinkState.Connecting
            wake.tryReceive() // un aviso que llegue durante el intento sí cuenta para el siguiente
            val cause: String = try {
                val connection =
                    connector.connect(profile.host, profile.port, profile.username, credentials())
                val connectedAt = System.nanoTime()
                val reason = try {
                    everConnected = true
                    _state.value = LinkState.Connected(connection)
                    connection.awaitDisconnect()
                } finally {
                    connection.close()
                }
                if ((System.nanoTime() - connectedAt) / 1_000_000 >= policy.stableAfterMs) attempt = 0
                "Conexión perdida: $reason"
            } catch (e: IOException) {
                val failure = e as? SshFailure ?: SshFailure.Unexpected(e)
                if (!everConnected || !failure.retryable) {
                    _state.value = LinkState.Failed(failure)
                    return
                }
                failure.message.orEmpty()
            }
            attempt++
            val delayMs = policy.delayFor(attempt)
            _state.value = LinkState.WaitingToRetry(attempt, delayMs, cause)
            // Ha vuelto la red: los siguientes intentos, si hacen falta, vuelven a ser seguidos.
            if (withTimeoutOrNull(delayMs) { wake.receive() } != null) attempt = 0
        }
    }
}
