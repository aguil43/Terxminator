package dev.terxminator.data

import androidx.room.Room
import dev.terxminator.ssh.HostKey
import dev.terxminator.ssh.ProfileAuth
import dev.terxminator.ssh.SshCredentials
import dev.terxminator.ssh.SshProfile
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.random.Random

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [31])
class BackupTest {
    @get:Rule val tmp = TemporaryFolder()

    /** Dos instalaciones: la que exporta y la nueva, con otra clave del Keystore. */
    private val oldDb = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), TerxDatabase::class.java).build()
    private val newDb = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), TerxDatabase::class.java).build()
    private val oldKey = testKey()
    private val newKey = testKey()
    private val old = DataStore(oldDb, SecretCipher { oldKey })
    private val new = DataStore(newDb, SecretCipher { newKey })
    private val oldHome by lazy { tmp.newFolder("home-vieja") }
    private val newHome by lazy { tmp.newFolder("home-nueva") }
    private val staging by lazy { File(tmp.root, "restaurando") }
    private val password = "una contraseña larga"
    private val fast = BackupFile.Scrypt(log2N = 10) // la real (2^15) tarda demasiado para los tests

    @After fun close() {
        oldDb.close()
        newDb.close()
    }

    private val pem = "-----BEGIN OPENSSH PRIVATE KEY-----\nAAAA\n-----END OPENSSH PRIVATE KEY-----\n"

    private fun fillOld() = runBlocking {
        val keyId = oldDb.keys().insert(
            KeyEntity(0, "id_ed25519", SecretCipher { oldKey }.encrypt(pem.toByteArray()), SecretCipher { oldKey }.encrypt("frase".toByteArray())),
        )
        old.profiles.save(SshProfile(label = "casa", host = "nas", username = "ana", auth = ProfileAuth.Password, startupCommand = "tmux"), "secreta ñ".toCharArray())
        old.profiles.save(SshProfile(label = "vps", host = "vps.example", port = 2222, username = "root", auth = ProfileAuth.Key(keyId)))
        old.hostKeys.trust(HostKey("nas", 22, "ssh-ed25519", "AAAAblob", "SHA256:abc"))
        File(oldHome, "notas.txt").writeText("hola")
        File(oldHome, "proyectos/web").mkdirs()
        File(oldHome, "proyectos/web/index.html").writeText("<h1>ñ</h1>")
        File(oldHome, "vacía").mkdir()
        File(oldHome, "grande.bin").writeBytes(Random(1).nextBytes(3 * BackupFile.CHUNK + 123))
    }

    private fun export(home: File = oldHome): ByteArray = runBlocking {
        ByteArrayOutputStream().also { old.backup.export(it, password.toCharArray(), home, {}, fast) }.toByteArray()
    }

    private fun import(file: ByteArray, mode: ImportMode = ImportMode.REPLACE, pass: String = password) = runBlocking {
        new.backup.import(ByteArrayInputStream(file), pass.toCharArray(), newHome, staging, mode)
    }

    @Test fun `todo vuelve en una instalacion nueva`() = runBlocking {
        fillOld()
        val report = import(export())

        val profiles = new.profiles.profiles.first()
        assertEquals(listOf("casa", "vps"), profiles.map { it.label })
        val casa = profiles.first { it.label == "casa" }
        assertEquals("tmux", casa.startupCommand)
        assertEquals("secreta ñ", (new.profiles.credentialsFor(casa) as SshCredentials.Password).value.concatToString())
        val vps = profiles.first { it.label == "vps" }
        assertEquals(2222, vps.port)
        val key = new.profiles.credentialsFor(vps) as SshCredentials.PrivateKey
        assertEquals(pem, key.pem)
        assertEquals("frase", key.passphrase?.concatToString())
        assertEquals("SHA256:abc", new.hostKeys.find("nas", 22).single().fingerprint)

        assertEquals("hola", File(newHome, "notas.txt").readText())
        assertEquals("<h1>ñ</h1>", File(newHome, "proyectos/web/index.html").readText())
        assertTrue(File(newHome, "vacía").isDirectory)
        assertArrayEquals(File(oldHome, "grande.bin").readBytes(), File(newHome, "grande.bin").readBytes())

        assertEquals(2, report.profilesAdded)
        assertEquals(1, report.keysAdded)
        assertEquals(1, report.hostsAdded)
        assertEquals("«vacía» es una carpeta", 3, report.files)
        assertFalse("la carpeta temporal se borra", staging.exists())
    }

    @Test fun `contrasena equivocada no cambia nada`() {
        fillOld()
        val file = export()
        assertThrows(WrongPasswordException::class.java) { import(file, pass = "otra") }
        assertNothingImported()
    }

    @Test fun `archivo cortado o alterado no cambia nada`() {
        fillOld()
        val file = export()
        for (bad in listOf(
            file.copyOf(file.size - 10), // cortado dentro del último bloque
            file.copyOf(file.size - (file.size - 35) % (BackupFile.CHUNK + 16)), // cortado justo tras un bloque completo
            file.copyOf().also { it[it.size / 2] = (it[it.size / 2] + 1).toByte() }, // un byte cambiado
            file.copyOf().also { it[12] = 11 }, // otra N de scrypt en la cabecera
        )) {
            assertThrows(IOException::class.java) { import(bad) }
            assertNothingImported()
        }
    }

    @Test fun `no es una copia`() {
        val error = assertThrows(IOException::class.java) { import("hola".toByteArray()) }
        assertTrue(error.message!!.contains("No es una copia"))
    }

    private fun assertNothingImported() = runBlocking {
        assertTrue(new.profiles.profiles.first().isEmpty())
        assertEquals(0, newHome.list()!!.size)
        assertFalse(staging.exists())
    }

    @Test fun `omitir o reemplazar perfiles existentes, sin duplicar llaves`() = runBlocking {
        fillOld()
        val file = export()
        new.profiles.save(SshProfile(label = "casa", host = "nas", username = "ana", auth = ProfileAuth.Password, startupCommand = "zsh"), "vieja".toCharArray())

        val skipped = import(file, ImportMode.SKIP)
        assertEquals(1, skipped.profilesSkipped)
        assertEquals(1, skipped.profilesAdded)
        val casa = new.profiles.profiles.first().single { it.label == "casa" }
        assertEquals("zsh", casa.startupCommand)

        val replaced = import(file, ImportMode.REPLACE)
        assertEquals(2, replaced.profilesReplaced)
        assertEquals("la llave ya estaba", 0, replaced.keysAdded)
        val again = new.profiles.profiles.first()
        assertEquals(2, again.size)
        assertEquals("tmux", again.single { it.label == "casa" }.startupCommand)
        assertEquals("secreta ñ", (new.profiles.credentialsFor(again.single { it.label == "casa" }) as SshCredentials.Password).value.concatToString())
    }

    @Test fun `los archivos existentes no se sobrescriben`() {
        fillOld()
        File(newHome, "notas.txt").writeText("mía")
        File(newHome, "proyectos").mkdir()
        File(newHome, "proyectos/otro.txt").writeText("sigue")
        val report = import(export())
        assertEquals("mía", File(newHome, "notas.txt").readText())
        assertEquals("hola", File(newHome, "notas (1).txt").readText())
        assertEquals("las carpetas se juntan", "sigue", File(newHome, "proyectos/otro.txt").readText())
        assertTrue(File(newHome, "proyectos/web/index.html").exists())
        assertEquals(1, report.renamed)
    }

    @Test fun `los enlaces simbolicos no se copian ni se siguen`() {
        fillOld()
        val outside = tmp.newFolder("fuera").apply { File(this, "privado").writeText("no") }
        Files.createSymbolicLink(File(oldHome, "enlace").toPath(), outside.toPath())
        val file = export()
        // En la tablet nueva, «proyectos» es un enlace a otra carpeta: no se escribe a través de él.
        Files.createSymbolicLink(File(newHome, "proyectos").toPath(), outside.toPath())
        import(file)
        assertFalse(File(newHome, "enlace").exists())
        assertFalse(File(outside, "web").exists())
        assertTrue(File(newHome, "proyectos (1)/web/index.html").exists())
    }

    @Test fun `rutas peligrosas en una copia manipulada`() {
        for (name in listOf("home/../fuera.txt", "home/a/../../x", "home//x", "home/./x")) {
            val out = ByteArrayOutputStream()
            ZipOutputStream(BackupFile.encrypt(out, password.toCharArray(), fast)).use { zip ->
                zip.putNextEntry(ZipEntry("datos.json"))
                zip.write("""{"version":1,"keys":[],"profiles":[],"hosts":[]}""".toByteArray())
                zip.putNextEntry(ZipEntry(name))
                zip.write("x".toByteArray())
            }
            assertThrows(name, IOException::class.java) { import(out.toByteArray()) }
            assertFalse(File(tmp.root, "fuera.txt").exists())
            assertEquals(0, newHome.list()!!.size)
        }
    }

    @Test fun `copia vacia`() {
        val report = import(export(home = File(tmp.root, "no-existe")))
        assertEquals(0, report.files)
        assertEquals(0, report.profilesAdded)
    }

    @Test fun `bloques justos`() {
        for (size in listOf(0, 1, BackupFile.CHUNK - 1, BackupFile.CHUNK, BackupFile.CHUNK + 1, 2 * BackupFile.CHUNK)) {
            val data = Random(size).nextBytes(size)
            val out = ByteArrayOutputStream()
            BackupFile.encrypt(out, password.toCharArray(), fast).use { it.write(data) }
            val back = BackupFile.decrypt(ByteArrayInputStream(out.toByteArray()), password.toCharArray()).use { it.readBytes() }
            assertArrayEquals("$size bytes", data, back)
        }
    }
}
