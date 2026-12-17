package dev.terxminator.ssh

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import net.schmizz.keepalive.KeepAliveProvider
import net.schmizz.keepalive.KeepAliveRunner
import net.schmizz.sshj.DefaultConfig
import net.schmizz.sshj.SSHClient
import net.schmizz.sshj.userauth.method.AuthKeyboardInteractive
import net.schmizz.sshj.userauth.method.AuthPassword
import net.schmizz.sshj.userauth.method.PasswordResponseProvider
import java.io.IOException

/** Abre conexiones autenticadas. Una instancia sirve para toda la app. */
class SshConnector(
    private val hostKeys: HostKeyStore,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val keepAliveSeconds: Int = 15,
) {
    init { installCryptoProvider() }

    /** Consume [credentials]: se borran de memoria al terminar, con éxito o sin él. */
    suspend fun connect(host: String, port: Int, username: String, credentials: SshCredentials): SshConnection {
        try {
            val verifier = KnownHostsVerifier(host, port, hostKeys.find(host, port))
            val config = DefaultConfig().apply { keepAliveProvider = KeepAliveProvider.KEEP_ALIVE }
            val client = SSHClient(config).apply {
                connectTimeout = CONNECT_TIMEOUT_MS
                timeout = keepAliveSeconds * 1_000
                socketFactory = SilenceDetectingSocketFactory((KEEPALIVE_MAX_MISSED + 1) * keepAliveSeconds * 1_000L)
                addHostKeyVerifier(verifier)
                // Debe fijarse antes de connect(): ahí arranca el hilo de keep-alive.
                (connection.keepAlive as? KeepAliveRunner)?.maxAliveCount = KEEPALIVE_MAX_MISSED
                connection.keepAlive.keepAliveInterval = keepAliveSeconds
            }
            val connection = SshConnection(client, io)
            try {
                sshCall(io) {
                    try {
                        client.connect(host, port)
                    } catch (e: IOException) {
                        throw verifier.rejection ?: e
                    }
                    client.authenticate(username, credentials)
                }
            } catch (t: Throwable) { // incluye la cancelación: sin esto se filtraría el socket
                connection.close()
                throw t
            }
            return connection
        } finally {
            credentials.wipe()
        }
    }

    private fun SSHClient.authenticate(username: String, credentials: SshCredentials) {
        when (credentials) {
            is SshCredentials.Password -> {
                val finder = passwordFinder(credentials.value)
                // Muchos servidores con PAM solo ofrecen keyboard-interactive.
                auth(username, AuthPassword(finder), AuthKeyboardInteractive(PasswordResponseProvider(finder)))
            }
            is SshCredentials.PrivateKey -> {
                authPublickey(username, loadPrivateKey(credentials.pem, credentials.passphrase))
            }
        }
    }

    private companion object {
        const val CONNECT_TIMEOUT_MS = 15_000
        const val KEEPALIVE_MAX_MISSED = 3
    }
}
