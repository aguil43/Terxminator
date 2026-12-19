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

    /** La llave reescrita la lee también ssh-keygen y sigue siendo la misma. */
    private fun rewrite(vararg options: String) {
        val file = keygen("una clave", *options)
        val public = File(file.path + ".pub").readText().split(" ").take(2)
        fun publicOf(pem: String, passphrase: String): List<String> {
            file.writeText(pem)
            val process = ProcessBuilder("ssh-keygen", "-y", "-P", passphrase, "-f", file.path).start()
            val output = process.inputStream.bufferedReader().readText()
            assertEquals(process.errorStream.bufferedReader().readText(), 0, process.waitFor())
            return output.trim().split(" ").take(2)
        }
        val original = file.readText()
        val changed = changeKeyPassphrase(original, "una clave".toCharArray(), "otra señal".toCharArray())
        checkPrivateKey(changed, "otra señal".toCharArray())
        assertTrue("no es correcta" in failure(changed, "una clave"))
        assertTrue("tiene passphrase" in failure(changed))
        assertEquals(public, publicOf(changed, "otra señal"))

        val open = changeKeyPassphrase(changed, "otra señal".toCharArray(), null)
        checkPrivateKey(open, null)
        assertEquals(public, publicOf(open, ""))
        val again = changeKeyPassphrase(open, null, "x".toCharArray())
        assertEquals(public, publicOf(again, "x"))
    }

    @Test fun `cambia la passphrase de ed25519`() = rewrite("-t", "ed25519")
    @Test fun `cambia la passphrase de ecdsa 256`() = rewrite("-t", "ecdsa", "-b", "256")
    @Test fun `cambia la passphrase de ecdsa 384`() = rewrite("-t", "ecdsa", "-b", "384")
    @Test fun `cambia la passphrase de ecdsa 521`() = rewrite("-t", "ecdsa", "-b", "521")
    @Test fun `cambia la passphrase de rsa`() = rewrite("-t", "rsa")
    @Test fun `cambia la passphrase de rsa en formato pem`() = rewrite("-t", "rsa", "-m", "PEM")
    @Test fun `cambia la passphrase de ecdsa en formato pem`() = rewrite("-t", "ecdsa", "-m", "PEM")

    @Test fun `no cambia la passphrase sin abrir antes la llave`() {
        val pem = keygen("una clave", "-t", "ed25519").readText()
        assertThrows(SshFailure.InvalidKey::class.java) {
            changeKeyPassphrase(pem, "otra".toCharArray(), "nueva".toCharArray())
        }
    }

    @Test fun `explica que se ha elegido la publica u otro archivo`() {
        val key = keygen("", "-t", "ed25519")
        assertTrue("llave pública" in failure(File(key.path + ".pub").readText()))
        assertTrue("no contiene" in failure("hola"))
        assertTrue("no contiene" in failure(""))
    }
}
