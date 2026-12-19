package dev.terxminator.data

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.IOException
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

internal fun testKey(): SecretKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()

/** El cifrado con una clave normal; que Android Keystore la entregue solo se comprueba en la tablet. */
class SecretCipherTest {
    private val key = testKey()
    private val cipher = SecretCipher { key }
    private val secret = "contraseña ñ".toByteArray()

    @Test fun `descifra lo que cifra y no deja el texto a la vista`() {
        val blob = cipher.encrypt(secret)
        assertArrayEquals(secret, cipher.decrypt(blob))
        assertFalse(String(blob, Charsets.ISO_8859_1).contains(String(secret, Charsets.ISO_8859_1)))
    }

    @Test fun `el mismo secreto no se cifra dos veces igual`() =
        assertFalse(cipher.encrypt(secret).contentEquals(cipher.encrypt(secret)))

    @Test fun `una credencial alterada o de otra clave se rechaza`() {
        val blob = cipher.encrypt(secret)
        assertThrows(IOException::class.java) { SecretCipher(::testKey).decrypt(blob) }
        blob[blob.lastIndex] = (blob.last().toInt() xor 1).toByte()
        assertThrows(IOException::class.java) { cipher.decrypt(blob) }
    }
}
