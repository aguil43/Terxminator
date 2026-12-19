package dev.terxminator.ssh

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import net.schmizz.sshj.sftp.SFTPException
import net.schmizz.sshj.userauth.UserAuthException
import java.io.IOException

sealed class SshFailure(message: String, cause: Throwable? = null) : IOException(message, cause) {
    /** Primera conexión a este host: el usuario debe comprobar la huella. */
    class HostKeyUnknown(val key: HostKey) : SshFailure("Host desconocido: ${key.fingerprint}")

    /** La clave no coincide con la guardada: posible suplantación. Nunca se acepta en silencio. */
    class HostKeyChanged(val key: HostKey) : SshFailure("La clave del host ha cambiado: ${key.fingerprint}")

    class AuthenticationFailed(cause: Throwable) : SshFailure("Autenticación rechazada", cause)
    class InvalidKey(message: String, cause: Throwable) : SshFailure(message, cause)
    class Network(cause: Throwable) : SshFailure(cause.message ?: cause.javaClass.simpleName, cause)
    /** El servidor rechazó una operación SFTP: permisos, ruta inexistente, etc. */
    class Sftp(cause: Throwable) : SshFailure(cause.message ?: "Error SFTP", cause)
    /** El destino ya está ocupado y no se ha tocado. */
    class AlreadyExists(val path: String) : SshFailure("Ya existe: $path")
    class Unexpected(cause: Throwable) : SshFailure(cause.message ?: cause.javaClass.simpleName, cause)

    val retryable: Boolean get() = this is Network
}

/** Ejecuta una llamada bloqueante de sshj fuera del hilo llamante y normaliza sus errores. */
internal suspend fun <T> sshCall(io: CoroutineDispatcher, block: () -> T): T = withContext(io) {
    try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: SshFailure) {
        throw e
    } catch (e: UserAuthException) {
        throw SshFailure.AuthenticationFailed(e)
    } catch (e: SFTPException) {
        throw SshFailure.Sftp(e)
    } catch (e: IOException) {
        throw SshFailure.Network(e)
    } catch (e: RuntimeException) { // sshj señala «no conectado» con IllegalStateException
        throw SshFailure.Unexpected(e)
    }
}
