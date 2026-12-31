package dev.terxminator.aurx

import org.bouncycastle.crypto.params.Ed25519PublicKeyParameters
import org.bouncycastle.crypto.signers.Ed25519Signer
import java.security.MessageDigest
import java.util.Base64

/*
 * Firma Ed25519 sobre los bytes exactos de index.json. Dos archivos de una línea:
 *   llave pública   aurx-key-v1 <id> <32 bytes en base64>
 *   index.json.sig  aurx-sig-v1 <id> <firma en base64>
 * El id son los primeros 16 hex del SHA-256 de la llave. Los escribe tools/firmar.py de aurx-ports.
 */

/** [repository]: el único índice que puede firmar, o null si cualquiera. */
class PublicKey private constructor(
    val id: String,
    val repository: String?,
    private val parameters: Ed25519PublicKeyParameters,
) {
    fun verifies(data: ByteArray, signature: ByteArray): Boolean = Ed25519Signer().run {
        init(false, parameters)
        update(data, 0, data.size)
        verifySignature(signature)
    }

    companion object {
        fun parse(text: String, repository: String? = null): PublicKey {
            val (id, bytes) = fields(text, "aurx-key-v1", 32) ?: untrusted("La llave pública no tiene el formato esperado")
            if (id != keyId(bytes)) untrusted("El identificador de la llave no corresponde a su contenido")
            val parameters = try {
                Ed25519PublicKeyParameters(bytes, 0)
            } catch (_: IllegalArgumentException) {
                untrusted("La llave pública no es válida")
            }
            return PublicKey(id, repository, parameters)
        }
    }
}

internal fun keyId(key: ByteArray): String =
    MessageDigest.getInstance("SHA-256").digest(key).take(8).joinToString("") { "%02x".format(it) }

/** La llave de [keys] que firmó [data]. Lanza [AurxException] si [signature] (el contenido del .sig) no es de ninguna. */
fun verifyIndex(data: ByteArray, signature: String, keys: List<PublicKey>): PublicKey {
    val (id, bytes) = fields(signature, "aurx-sig-v1", 64) ?: untrusted("La firma del índice no tiene el formato esperado")
    val candidates = keys.filter { it.id == id }
    if (candidates.isEmpty()) untrusted("El índice está firmado con una llave que no es de confianza ($id)")
    return candidates.find { it.verifies(data, bytes) } ?: untrusted("La firma del índice no es válida")
}

/** El id y los [size] bytes de una línea `<tipo> <id> <base64>`, o null. */
private fun fields(text: String, type: String, size: Int): Pair<String, ByteArray>? {
    val parts = text.removeSuffix("\n").removeSuffix("\r").split(' ')
    if (parts.size != 3 || parts[0] != type || !parts[1].matches(Regex("[0-9a-f]{16}"))) return null
    val bytes = try {
        Base64.getDecoder().decode(parts[2])
    } catch (_: IllegalArgumentException) {
        return null
    }
    return if (bytes.size == size) parts[1] to bytes else null
}

private fun untrusted(message: String): Nothing = throw AurxException(Exit.UNTRUSTED, message)
