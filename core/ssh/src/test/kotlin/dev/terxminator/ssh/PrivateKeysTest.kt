package dev.terxminator.ssh

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** Usa llaves reales creadas con ssh-keygen, que debe estar instalado. */
class PrivateKeysTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun keygen(passphrase: String, vararg options: String): File {
        val file = File(tmp.root, "llave")
        val command = listOf("ssh-keygen", "-q", "-N", passphrase, "-f", file.path) + options
        assertEquals(0, ProcessBuilder(command).inheritIO().start().waitFor())
        return file
    }

    private fun failure(pem: String, passphrase: String? = null) =
        assertThrows(SshFailure.InvalidKey::class.java) { checkPrivateKey(pem, passphrase?.toCharArray()) }.message!!

    private fun check(vararg options: String) {
        val open = keygen("", *options)
        checkPrivateKey(open.readText(), null)
        tmp.root.listFiles()!!.forEach { it.delete() }
        val locked = keygen("una clave", *options).readText()
        checkPrivateKey(locked, "una clave".toCharArray())
        assertTrue("tiene passphrase" in failure(locked))
        assertTrue("no es correcta" in failure(locked, "otra"))
    }

    @Test fun `acepta ed25519`() = check("-t", "ed25519")
    @Test fun `acepta ecdsa`() = check("-t", "ecdsa")
    @Test fun `acepta rsa`() = check("-t", "rsa")
    @Test fun `acepta rsa en formato pem`() = check("-t", "rsa", "-m", "PEM")

    @Test fun `explica que se ha elegido la publica u otro archivo`() {
        val key = keygen("", "-t", "ed25519")
        assertTrue("llave pública" in failure(File(key.path + ".pub").readText()))
        assertTrue("no contiene" in failure("hola"))
        assertTrue("no contiene" in failure(""))
    }
}
