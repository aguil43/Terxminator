package dev.terxminator.session

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicLong

/** Dueño de todas las sesiones. Tiene alcance de proceso, así que una rotación no las afecta. */
class SessionManager(
    private val backendFactory: TerminalBackendFactory,
    private val scope: CoroutineScope,
) {
    private val nextId = AtomicLong(1)
    private val _sessions = MutableStateFlow<List<TerminalSession>>(emptyList())
    val sessions: StateFlow<List<TerminalSession>> = _sessions.asStateFlow()

    /** Cada sesión crea su propio transporte: el mismo perfil abierto dos veces son dos conexiones. */
    fun open(transport: TransportFactory): TerminalSession {
        val session = TerminalSession(
            id = nextId.getAndIncrement(),
            transportFactory = transport,
            backendFactory = backendFactory,
            parentScope = scope,
        )
        _sessions.update { it + session }
        return session
    }

    fun close(id: Long) {
        val session = _sessions.value.firstOrNull { it.id == id } ?: return
        _sessions.update { list -> list.filterNot { it.id == id } }
        scope.launch { session.close() }
    }

    fun closeAll() = _sessions.value.forEach { close(it.id) }

    fun onNetworkAvailable() = _sessions.value.forEach { it.onNetworkAvailable() }
}
