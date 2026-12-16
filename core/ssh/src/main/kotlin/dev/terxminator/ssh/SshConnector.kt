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
import net.schmizz.sshj.userauth.password.PasswordFinder
import net.schmizz.sshj.userauth.password.Resource
import org.bouncycastle.jce.provider.BouncyCastleProvider
import java.io.IOException
import java.security.Security

/** Abre conexiones autenticadas. Una instancia sirve para toda la app. */
class SshConnector(
    private val hostKeys: HostKeyStore,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {
    init { installCryptoProvider() }

    /** Consume [credentials]: se borran de memoria al terminar, con éxito o sin él. */
    suspend fun connect(host: String, port: Int, username: String, credentials: SshCredentials): SshConnection {
        try {
            val verifier = KnownHostsVerifier(host, port, hostKeys.find(host, port))
            val config = DefaultConfig().apply { keepAliveProvider = KeepAliveProvider.KEEP_ALIVE }
            val client = SSHClient(config).apply {
                connectTimeout = CONNECT_TIMEOUT_MS
                addHostKeyVerifier(verifier)
                // Debe fijarse antes de connect(): ahí arranca el hilo de keep-alive.
                (connection.keepAlive as? KeepAliveRunner)?.maxAliveCount = KEEPALIVE_MAX_MISSED
                connection.keepAlive.keepAliveInterval = KEEPALIVE_SECONDS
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
                val key = try {
                    val finder = credentials.passphrase?.let(::passwordFinder)
                    loadKeys(credentials.pem, null, finder).also { it.private } // fuerza el descifrado
                } catch (e: IOException) {
                    throw SshFailure.InvalidKey(e)
                } catch (e: RuntimeException) {
                    throw SshFailure.InvalidKey(e)
                }
                authPublickey(username, key)
            }
        }
    }

    /** Devuelve copias porque sshj borra el array que recibe y puede pedirlo más de una vez. */
    private fun passwordFinder(secret: CharArray) = object : PasswordFinder {
        override fun reqPassword(resource: Resource<*>?): CharArray = secret.copyOf()
        override fun shouldRetry(resource: Resource<*>?): Boolean = false
    }

    private companion object {
        const val CONNECT_TIMEOUT_MS = 15_000
        const val KEEPALIVE_SECONDS = 15
        const val KEEPALIVE_MAX_MISSED = 3

        /** Android trae un proveedor «BC» recortado, sin los algoritmos que SSH necesita. */
        @Synchronized
        fun installCryptoProvider() {
            val name = BouncyCastleProvider.PROVIDER_NAME
            if (Security.getProvider(name) is BouncyCastleProvider) return
            Security.removeProvider(name)
            Security.addProvider(BouncyCastleProvider())
        }
    }
}
