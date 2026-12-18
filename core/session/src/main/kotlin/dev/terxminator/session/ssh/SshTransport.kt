package dev.terxminator.session.ssh

import dev.terxminator.session.TerminalChannel
import dev.terxminator.session.TerminalEndpoint
import dev.terxminator.session.TerminalSession
import dev.terxminator.session.TerminalTransport
import dev.terxminator.session.TransportFactory
import dev.terxminator.session.TransportState
import dev.terxminator.ssh.HostKeyStore
import dev.terxminator.ssh.LinkState
import dev.terxminator.ssh.SftpSession
import dev.terxminator.ssh.ShellChannel
import dev.terxminator.ssh.SshConnection
import dev.terxminator.ssh.SshConnector
import dev.terxminator.ssh.SshCredentials
import dev.terxminator.ssh.SshFailure
import dev.terxminator.ssh.SshLink
import dev.terxminator.ssh.SshProfile
import dev.terxminator.ssh.TermSize
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import java.io.IOException

/** Archivos del equipo remoto, para los transportes que los ofrecen. */
interface RemoteFiles {
    /** Sobre la conexión actual. No conservar la instancia: caduca al reconectar. */
    suspend fun sftp(): SftpSession
}

/** Confirmación de claves de host tras [SshFailure.HostKeyUnknown] o [SshFailure.HostKeyChanged]. */
interface HostKeyVerifier {
    /** Guarda la clave y vuelve a conectar. */
    suspend fun trust(failure: SshFailure.HostKeyUnknown)

    /** Tras un cambio de clave: olvida la anterior y vuelve a pedir confirmación de la huella. */
    suspend fun forgetHostKey()
}

val TerminalSession.files: RemoteFiles? get() = transport as? RemoteFiles
val TerminalSession.hostKeys: HostKeyVerifier? get() = transport as? HostKeyVerifier

/** Una conexión SSH por sesión, con la reconexión de [SshLink]. */
class SshTransport(
    connector: SshConnector,
    val profile: SshProfile,
    private val hostKeyStore: HostKeyStore,
    credentials: suspend () -> SshCredentials,
    scope: CoroutineScope,
) : TerminalTransport, RemoteFiles, HostKeyVerifier {
    private val link = SshLink(connector, profile, credentials, scope)

    override val title = profile.label
    override val subtitle = "${profile.username}@${profile.host}:${profile.port}"
    override val startupCommand = profile.startupCommand

    override val state: Flow<TransportState> = link.state.map { linkState ->
        when (linkState) {
            LinkState.Closed -> TransportState.Idle
            LinkState.Connecting -> TransportState.Connecting
            is LinkState.Connected -> TransportState.Ready(SshEndpoint(linkState.connection))
            is LinkState.WaitingToRetry ->
                TransportState.WaitingToRetry(linkState.attempt, linkState.delayMs, linkState.cause)
            is LinkState.Failed -> TransportState.Failed(linkState.failure)
        }
    }

    override fun start() = link.start()

    override fun retryNow() = link.retryNow()

    override suspend fun close() = link.close()

    override suspend fun sftp(): SftpSession {
        val connected = link.state.value as? LinkState.Connected
            ?: throw IOException("La sesión no está conectada")
        return connected.connection.sftp()
    }

    override suspend fun trust(failure: SshFailure.HostKeyUnknown) {
        hostKeyStore.trust(failure.key)
        link.start()
    }

    override suspend fun forgetHostKey() {
        hostKeyStore.forget(profile.host, profile.port)
        link.start()
    }

    companion object {
        fun factory(
            connector: SshConnector,
            profile: SshProfile,
            hostKeyStore: HostKeyStore,
            credentials: suspend () -> SshCredentials,
        ) = TransportFactory { scope -> SshTransport(connector, profile, hostKeyStore, credentials, scope) }
    }
}

private class SshEndpoint(private val connection: SshConnection) : TerminalEndpoint {
    override val isAlive get() = connection.isConnected

    override suspend fun openChannel(size: TermSize): TerminalChannel = SshChannel(connection.openShell(size))
}

private class SshChannel(private val shell: ShellChannel) : TerminalChannel {
    override suspend fun pump(onOutput: (ByteArray) -> Unit) = shell.pump(onOutput)
    override suspend fun write(data: ByteArray) = shell.write(data)
    override suspend fun resize(size: TermSize) = shell.resize(size)
    override suspend fun close() = shell.close()
}
