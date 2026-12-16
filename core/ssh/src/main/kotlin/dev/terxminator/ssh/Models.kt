package dev.terxminator.ssh

/** Perfil guardado. No contiene secretos: solo indica qué credencial hay que resolver. */
data class SshProfile(
    val id: Long = 0,
    val label: String,
    val host: String,
    val port: Int = 22,
    val username: String,
    val auth: ProfileAuth,
    /** Se ejecuta en cada shell nueva, p. ej. `tmux new -A -s main` para sobrevivir a reconexiones. */
    val startupCommand: String? = null,
)

sealed interface ProfileAuth {
    data object Password : ProfileAuth
    data class Key(val keyId: Long) : ProfileAuth
}

/** Secretos ya descifrados, vivos solo durante la autenticación. */
sealed interface SshCredentials {
    fun wipe()

    class Password(val value: CharArray) : SshCredentials {
        override fun wipe() = value.fill('\u0000')
    }

    class PrivateKey(val pem: String, val passphrase: CharArray?) : SshCredentials {
        override fun wipe() { passphrase?.fill('\u0000') }
    }
}

data class TermSize(val cols: Int, val rows: Int)

/** Clave pública de un host; [blob] es su codificación SSH en Base64, como en known_hosts. */
data class HostKey(val host: String, val port: Int, val type: String, val blob: String, val fingerprint: String)

interface HostKeyStore {
    suspend fun find(host: String, port: Int): List<HostKey>
    suspend fun trust(key: HostKey)
    suspend fun forget(host: String, port: Int)
}
