package dev.terxminator.data

import android.content.Context
import android.database.sqlite.SQLiteConstraintException
import androidx.room.Room
import dev.terxminator.ssh.HostKey
import dev.terxminator.ssh.HostKeyStore
import dev.terxminator.ssh.ProfileAuth
import dev.terxminator.ssh.SshCredentials
import dev.terxminator.ssh.SshProfile
import dev.terxminator.ssh.changeKeyPassphrase
import dev.terxminator.ssh.checkPrivateKey
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.CharBuffer

data class StoredKey(val id: Long, val label: String, val hasPassphrase: Boolean)

/** Punto de entrada del módulo: oculta Room y el cifrado al resto de la app. */
class DataStore internal constructor(db: TerxDatabase, cipher: SecretCipher) {
    constructor(context: Context) : this(
        Room.databaseBuilder(context.applicationContext, TerxDatabase::class.java, "terxminator.db").build(),
        SecretCipher(),
    )

    val profiles = ProfileRepository(db.profiles(), db.keys(), cipher)
    val keys = KeyRepository(db.keys(), cipher)
    val hostKeys: HostKeyStore = RoomHostKeyStore(db.knownHosts())
    val backup = BackupRepository(db, cipher)
}

class ProfileRepository internal constructor(
    private val dao: ProfileDao,
    private val keys: KeyDao,
    private val cipher: SecretCipher,
) {
    val profiles: Flow<List<SshProfile>> = dao.observe().map { rows -> rows.map { it.toProfile() } }

    /** [password] = null conserva la contraseña ya guardada. */
    suspend fun save(profile: SshProfile, password: CharArray? = null) = withContext(Dispatchers.IO) {
        val keyId = (profile.auth as? ProfileAuth.Key)?.keyId
        val encrypted = when {
            keyId != null -> null
            password != null -> cipher.encryptChars(password)
            else -> dao.get(profile.id)?.encryptedPassword
        }
        dao.upsert(
            ProfileEntity(
                id = profile.id,
                label = profile.label,
                host = profile.host,
                port = profile.port,
                username = profile.username,
                keyId = keyId,
                encryptedPassword = encrypted,
                startupCommand = profile.startupCommand,
            ),
        )
    }

    suspend fun delete(id: Long) = dao.delete(id)

    suspend fun credentialsFor(profile: SshProfile): SshCredentials = withContext(Dispatchers.IO) {
        when (val auth = profile.auth) {
            ProfileAuth.Password -> {
                val blob = dao.get(profile.id)?.encryptedPassword
                    ?: throw IOException("El perfil no tiene contraseña guardada")
                SshCredentials.Password(cipher.decryptChars(blob))
            }
            is ProfileAuth.Key -> {
                val key = keys.get(auth.keyId) ?: throw IOException("La llave del perfil ya no existe")
                SshCredentials.PrivateKey(
                    pem = cipher.decrypt(key.encryptedPem).decodeToString(),
                    passphrase = key.encryptedPassphrase?.let(cipher::decryptChars),
                )
            }
        }
    }

    private fun ProfileEntity.toProfile() = SshProfile(
        id = id,
        label = label,
        host = host,
        port = port,
        username = username,
        auth = keyId?.let { ProfileAuth.Key(it) } ?: ProfileAuth.Password,
        startupCommand = startupCommand,
    )
}

class KeyRepository internal constructor(private val dao: KeyDao, private val cipher: SecretCipher) {
    val keys: Flow<List<StoredKey>> = dao.observe().map { rows -> rows.map { StoredKey(it.id, it.label, it.hasPassphrase) } }

    /** Comprueba la llave antes de guardarla, para avisar aquí y no al conectar. */
    suspend fun import(label: String, pem: ByteArray, passphrase: CharArray?): Long =
        withContext(Dispatchers.IO) {
            checkPrivateKey(pem.decodeToString(), passphrase)
            dao.insert(
                KeyEntity(
                    id = 0,
                    label = label,
                    encryptedPem = cipher.encrypt(pem),
                    encryptedPassphrase = passphrase?.let(cipher::encryptChars),
                ),
            )
        }

    /** Vuelve a cifrar la llave con [new], o la deja sin passphrase si es null. La actual ya está guardada. */
    suspend fun changePassphrase(id: Long, new: CharArray?) = withContext(Dispatchers.IO) {
        val key = dao.get(id) ?: throw IOException("La llave ya no existe")
        val current = key.encryptedPassphrase?.let(cipher::decryptChars)
        try {
            val pem = changeKeyPassphrase(cipher.decrypt(key.encryptedPem).decodeToString(), current, new)
            val updated =
                dao.replaceSecrets(id, cipher.encrypt(pem.encodeToByteArray()), new?.let(cipher::encryptChars))
            if (updated == 0) throw IOException("La llave ya no existe")
        } finally {
            current?.fill('\u0000')
        }
    }

    /** Falla, diciendo cuáles, si algún perfil todavía usa la llave. */
    suspend fun delete(id: Long) {
        try {
            dao.delete(id)
        } catch (e: SQLiteConstraintException) {
            throw IOException("La llave está en uso: ${dao.profilesUsing(id).joinToString()}", e)
        }
    }
}

internal class RoomHostKeyStore(private val dao: KnownHostDao) : HostKeyStore {
    override suspend fun find(host: String, port: Int) =
        dao.find(host, port).map { HostKey(it.host, it.port, it.type, it.blob, it.fingerprint) }

    override suspend fun trust(key: HostKey) =
        dao.put(KnownHostEntity(key.host, key.port, key.type, key.blob, key.fingerprint))

    override suspend fun forget(host: String, port: Int) = dao.delete(host, port)
}

private fun SecretCipher.encryptChars(chars: CharArray): ByteArray {
    val encoded = Charsets.UTF_8.encode(CharBuffer.wrap(chars))
    val bytes = ByteArray(encoded.remaining()).also { encoded.get(it) }
    return try { encrypt(bytes) } finally { bytes.fill(0) }
}

private fun SecretCipher.decryptChars(blob: ByteArray): CharArray {
    val bytes = decrypt(blob)
    return try {
        val decoded = Charsets.UTF_8.decode(ByteBuffer.wrap(bytes))
        CharArray(decoded.remaining()).also { decoded.get(it) }
    } finally {
        bytes.fill(0)
    }
}
