package dev.terxminator.session

import dev.terxminator.ssh.TermSize
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow

/**
 * De dónde salen las shells de una sesión: hoy una conexión SSH; en el futuro, un proceso local.
 * [TerminalSession] solo conoce esta interfaz. Lo propio de cada transporte (archivos remotos,
 * claves de host) lo implementa el transporte aparte y se consulta con `session.transport as? …`;
 * ver el paquete `ssh`.
 */
interface TerminalTransport {
    /** Nombre corto para la interfaz, p. ej. el del perfil. */
    val title: String

    /** Detalle para la interfaz, p. ej. `usuario@host:22`. */
    val subtitle: String

    /** Se escribe en cada shell nueva, seguido de Enter. */
    val startupCommand: String?

    val state: Flow<TransportState>

    /** Conecta, o reintenta tras un fallo. No hace nada si ya está en marcha. */
    fun start()

    /** Adelanta el próximo reintento, p. ej. al volver la red. */
    fun retryNow()

    suspend fun close()
}

sealed interface TransportState {
    /** Sin conectar: estado inicial, o tras [TerminalTransport.close]. */
    data object Idle : TransportState
    data object Connecting : TransportState
    data class Ready(val endpoint: TerminalEndpoint) : TransportState
    data class WaitingToRetry(val attempt: Int, val delayMs: Long, val cause: String) : TransportState

    /** Necesita al usuario: no se reintenta solo. */
    data class Failed(val cause: Throwable) : TransportState
}

/** Un transporte listo para abrir shells. Deja de servir al reconectar. */
interface TerminalEndpoint {
    /** false si se perdió: un fin de la shell se debe entonces al corte, no a un `exit`. */
    val isAlive: Boolean

    suspend fun openChannel(size: TermSize): TerminalChannel
}

/** Una shell abierta con su terminal. */
interface TerminalChannel {
    /**
     * Entrega la salida hasta que la shell termina y devuelve su código de salida (null si no lo
     * hay). Lanza IOException si se pierde el transporte.
     */
    suspend fun pump(onOutput: (ByteArray) -> Unit): Int?

    suspend fun write(data: ByteArray)
    suspend fun resize(size: TermSize)
    suspend fun close()
}

/** Crea el transporte de una sesión dentro de su ámbito, que se cancela al cerrarla. */
fun interface TransportFactory {
    fun create(scope: CoroutineScope): TerminalTransport
}
