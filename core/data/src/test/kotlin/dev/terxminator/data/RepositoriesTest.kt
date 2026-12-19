package dev.terxminator.data

import androidx.room.Room
import dev.terxminator.ssh.HostKey
import dev.terxminator.ssh.ProfileAuth
import dev.terxminator.ssh.SshCredentials
import dev.terxminator.ssh.SshFailure
import dev.terxminator.ssh.SshProfile
import dev.terxminator.ssh.checkPrivateKey
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException

/** Los repositorios sobre una base en memoria. Usa llaves reales creadas con ssh-keygen. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [31]) // Android 12, como la tablet de pruebas
class RepositoriesTest {
    @get:Rule val tmp = TemporaryFolder()

    private val db =
        Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), TerxDatabase::class.java).build()
    private val aes = testKey()
    private val cipher = SecretCipher { aes }
    private val profiles = ProfileRepository(db.profiles(), db.keys(), cipher)
    private val keys = KeyRepository(db.keys(), cipher)
    private val hosts = RoomHostKeyStore(db.knownHosts())

    @After fun close() = db.close()

    private val draft =
        SshProfile(label = "casa", host = "nas", username = "ana", auth = ProfileAuth.Password, startupCommand = "tmux")

    private suspend fun saved(profile: SshProfile = draft, password: String? = "secreta"): SshProfile {
        profiles.save(profile, password?.toCharArray())
        return profiles.profiles.first().single { it.label == profile.label }
    }

    private suspend fun passwordOf(profile: SshProfile) =
        (profiles.credentialsFor(profile) as SshCredentials.Password).value.concatToString()

    private fun keygen(passphrase: String): ByteArray {
        val file = File(tmp.root, "llave").apply { delete() }
        File(tmp.root, "llave.pub").delete()
        val command = listOf("ssh-keygen", "-q", "-t", "ed25519", "-N", passphrase, "-f", file.path)
        assertEquals(0, ProcessBuilder(command).start().waitFor())
        return file.readBytes()
    }

    @Test fun `un perfil se recupera igual y su contrasena se guarda cifrada`() = runBlocking {
        val profile = saved(password = "señal")
        assertEquals(draft.copy(id = profile.id), profile)
        assertEquals("señal", passwordOf(profile))
        assertFalse("señal" in db.profiles().get(profile.id)!!.encryptedPassword!!.decodeToString())
    }

    @Test fun `editar sin contrasena conserva la anterior y con ella la cambia`() = runBlocking {
        val profile = saved()
        profiles.save(profile.copy(host = "otro"))
        assertEquals("otro", profiles.profiles.first().single().host)
        assertEquals("secreta", passwordOf(profile))
        profiles.save(profile, "nueva".toCharArray())
        assertEquals("nueva", passwordOf(profile))
    }

    @Test fun `pasar a llave olvida la contrasena`() = runBlocking {
        val keyId = keys.import("llave", keygen(""), null)
        val profile = saved()
        profiles.save(profile.copy(auth = ProfileAuth.Key(keyId)))
        assertNull(db.profiles().get(profile.id)!!.encryptedPassword)
    }

    @Test fun `borrar un perfil lo quita de la lista`() = runBlocking {
        profiles.delete(saved().id)
        assertTrue(profiles.profiles.first().isEmpty())
    }

    @Test fun `una llave con passphrase se entrega completa y se guarda cifrada`() = runBlocking {
        val pem = keygen("una clave")
        val keyId = keys.import("llave", pem, "una clave".toCharArray())
        val credentials =
            profiles.credentialsFor(saved(draft.copy(auth = ProfileAuth.Key(keyId)), null)) as SshCredentials.PrivateKey
        assertEquals(pem.decodeToString(), credentials.pem)
        assertEquals("una clave", credentials.passphrase!!.concatToString())
        assertFalse("PRIVATE KEY" in db.keys().get(keyId)!!.encryptedPem.decodeToString())
    }

    @Test fun `una llave con passphrase equivocada no se guarda`() = runBlocking {
        val pem = keygen("una clave")
        assertThrows(SshFailure.InvalidKey::class.java) {
            runBlocking { keys.import("llave", pem, "otra".toCharArray()) }
        }
        assertTrue(keys.keys.first().isEmpty())
    }

    @Test fun `una llave en uso no se borra y una libre si`() = runBlocking {
        val keyId = keys.import("llave", keygen(""), null)
        val profile = saved(draft.copy(auth = ProfileAuth.Key(keyId)), null)
        val failure = assertThrows(IOException::class.java) { runBlocking { keys.delete(keyId) } }
        assertEquals("La llave está en uso: casa", failure.message)
        assertEquals(listOf(StoredKey(keyId, "llave", hasPassphrase = false)), keys.keys.first())
        profiles.delete(profile.id)
        keys.delete(keyId)
        assertTrue(keys.keys.first().isEmpty())
    }

    @Test fun `cambiar la passphrase vale para los perfiles que ya usan la llave`() = runBlocking {
        val pem = keygen("una clave")
        val keyId = keys.import("llave", pem, "una clave".toCharArray())
        val profile = saved(draft.copy(auth = ProfileAuth.Key(keyId)), null)
        suspend fun credentials() = profiles.credentialsFor(profile) as SshCredentials.PrivateKey

        keys.changePassphrase(keyId, "nueva".toCharArray())
        val changed = credentials()
        assertEquals("nueva", changed.passphrase!!.concatToString())
        checkPrivateKey(changed.pem, changed.passphrase)
        assertThrows(SshFailure.InvalidKey::class.java) { checkPrivateKey(changed.pem, "una clave".toCharArray()) }
        assertFalse("PRIVATE KEY" in db.keys().get(keyId)!!.encryptedPem.decodeToString())
        assertTrue(keys.keys.first().single().hasPassphrase)

        keys.changePassphrase(keyId, null)
        assertNull(credentials().passphrase)
        checkPrivateKey(credentials().pem, null)
        assertFalse(keys.keys.first().single().hasPassphrase)
    }

    @Test fun `cambiar la passphrase de una llave borrada lo dice`() = runBlocking {
        val failure = assertThrows(IOException::class.java) { runBlocking { keys.changePassphrase(7, null) } }
        assertEquals("La llave ya no existe", failure.message)
    }

    @Test fun `sin credencial guardada se explica el motivo`() = runBlocking {
        val profile = saved(password = null)
        val failure = assertThrows(IOException::class.java) { runBlocking { profiles.credentialsFor(profile) } }
        assertTrue("no tiene contraseña" in failure.message!!)
    }

    @Test fun `los hosts conocidos distinguen puerto y se olvidan por separado`() = runBlocking {
        val key = HostKey("nas", 22, "ssh-ed25519", "AAAA", "SHA256:a")
        val other = key.copy(port = 2222, blob = "BBBB")
        hosts.trust(key)
        hosts.trust(other)
        assertEquals(listOf(key), hosts.find("nas", 22))
        hosts.forget("nas", 22)
        assertTrue(hosts.find("nas", 22).isEmpty())
        assertEquals(listOf(other), hosts.find("nas", 2222))
    }
}
