package dev.terxminator.ssh

import com.hierynomus.sshj.userauth.keyprovider.bcrypt.BCrypt
import net.schmizz.sshj.common.Buffer
import org.bouncycastle.asn1.ASN1OctetString
import org.bouncycastle.asn1.pkcs.PrivateKeyInfo
import org.bouncycastle.crypto.params.Ed25519PrivateKeyParameters
import java.io.IOException
import java.nio.CharBuffer
import java.security.PrivateKey
import java.security.PublicKey
import java.security.SecureRandom
import java.security.interfaces.ECPrivateKey
import java.security.interfaces.RSAPrivateCrtKey
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Escribe la llave en el formato de OpenSSH (`openssh-key-v1`, descrito en su PROTOCOL.key), cifrada
 * con [passphrase] o sin cifrar si es null. Hace falta porque BouncyCastle solo sabe escribirlo sin
 * cifrar y sshj solo lo lee.
 */
internal fun writeOpenSshKey(private: PrivateKey, public: PublicKey, passphrase: CharArray?): String {
    val random = SecureRandom()
    val publicBlob = Buffer.PlainBuffer().putPublicKey(public).compactData
    val check = random.nextInt().toLong() and 0xffffffffL // repetido: así se detecta una passphrase errónea
    val secret = Buffer.PlainBuffer().putUInt32(check).putUInt32(check)
        .putRawBytes(keyFields(private, public))
        .putString("") // comentario
    val blockSize = if (passphrase == null) 8 else AES_BLOCK
    var pad = 0
    while (secret.available() % blockSize != 0) secret.putByte((++pad).toByte())
    val plain = secret.compactData

    val out = Buffer.PlainBuffer().putRawBytes(MAGIC)
    val payload = if (passphrase == null) {
        out.putString("none").putString("none").putString("")
        plain
    } else {
        val salt = ByteArray(16).also(random::nextBytes)
        out.putString("aes256-ctr").putString("bcrypt")
            .putString(Buffer.PlainBuffer().putString(salt).putUInt32(ROUNDS.toLong()).compactData)
        encrypt(plain, passphrase, salt).also { plain.fill(0) }
    }
    out.putUInt32(1).putString(publicBlob).putString(payload)
    val body = Base64.getMimeEncoder(70, "\n".toByteArray()).encodeToString(out.compactData)
    return "-----BEGIN OPENSSH PRIVATE KEY-----\n$body\n-----END OPENSSH PRIVATE KEY-----\n"
}

/** Tipo y números de la llave. Salvo en RSA, son los de la pública seguidos de la parte secreta. */
internal fun keyFields(private: PrivateKey, public: PublicKey): ByteArray = when {
    private is RSAPrivateCrtKey -> Buffer.PlainBuffer().putString("ssh-rsa")
        .putMPInt(private.modulus)
        .putMPInt(private.publicExponent)
        .putMPInt(private.privateExponent)
        .putMPInt(private.crtCoefficient)
        .putMPInt(private.primeP)
        .putMPInt(private.primeQ)
        .compactData
    private is ECPrivateKey -> Buffer.PlainBuffer().putPublicKey(public).putMPInt(private.s).compactData
    private.algorithm == "Ed25519" || private.algorithm == "EdDSA" -> {
        val encoded = PrivateKeyInfo.getInstance(private.encoded).parsePrivateKey()
        val seed = ASN1OctetString.getInstance(encoded).octets
        val point = Ed25519PrivateKeyParameters(seed).generatePublicKey().encoded
        Buffer.PlainBuffer().putPublicKey(public).putString(seed + point).compactData
    }
    else -> throw IOException("No se puede cambiar la passphrase de una llave ${private.algorithm}")
}

private fun encrypt(plain: ByteArray, passphrase: CharArray, salt: ByteArray): ByteArray {
    val encoded = Charsets.UTF_8.encode(CharBuffer.wrap(passphrase))
    val secret = ByteArray(encoded.remaining()).also { encoded.get(it) }
    val derived = ByteArray(AES_KEY + AES_BLOCK)
    try {
        BCrypt().pbkdf(secret, salt, ROUNDS, derived)
        val cipher = Cipher.getInstance("AES/CTR/NoPadding")
        cipher.init(
            Cipher.ENCRYPT_MODE,
            SecretKeySpec(derived, 0, AES_KEY, "AES"),
            IvParameterSpec(derived, AES_KEY, AES_BLOCK),
        )
        return cipher.doFinal(plain)
    } finally {
        secret.fill(0)
        derived.fill(0)
    }
}

private val MAGIC = "openssh-key-v1\u0000".toByteArray()
private const val AES_KEY = 32
private const val AES_BLOCK = 16
private const val ROUNDS = 16 // el valor clásico de ssh-keygen: se paga en cada conexión
