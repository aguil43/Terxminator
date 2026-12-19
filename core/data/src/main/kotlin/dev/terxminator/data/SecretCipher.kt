package dev.terxminator.data

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.IOException
import java.security.GeneralSecurityException
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * AES-GCM con una clave no exportable del Android Keystore. Formato: IV (12 bytes) + cifrado.
 * [key] solo se sustituye en los tests, donde no hay Keystore.
 */
internal class SecretCipher(private val key: () -> SecretKey = ::keystoreKey) {
    fun encrypt(plain: ByteArray): ByteArray {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key())
        return cipher.iv + cipher.doFinal(plain)
    }

    fun decrypt(blob: ByteArray): ByteArray = try {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, blob, 0, IV_SIZE))
        cipher.doFinal(blob, IV_SIZE, blob.size - IV_SIZE)
    } catch (e: GeneralSecurityException) {
        throw IOException("No se pudo descifrar la credencial guardada; vuelve a introducirla", e)
    }

    private companion object {
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val IV_SIZE = 12
    }
}

private const val PROVIDER = "AndroidKeyStore"
private const val ALIAS = "terxminator.secrets.v1"
private val keystoreLock = Any()

/** La clave de la app; la crea la primera vez. */
private fun keystoreKey(): SecretKey = synchronized(keystoreLock) {
    val store = KeyStore.getInstance(PROVIDER).apply { load(null) }
    (store.getKey(ALIAS, null) as? SecretKey)?.let { return it }
    val spec = KeyGenParameterSpec.Builder(
        ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
    )
        .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
        .setKeySize(256)
        .build()
    KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, PROVIDER)
        .apply { init(spec) }
        .generateKey()
}
