package dev.terxminator.session

import dev.terxminator.ssh.FileAccess

/** Para los transportes que dan acceso a archivos: los del servidor, o los de la tablet. */
interface SessionFiles {
    /** No conservar la instancia: en SSH caduca al reconectar. */
    suspend fun openFiles(): FileAccess
}

val TerminalSession.files: SessionFiles? get() = transport as? SessionFiles
