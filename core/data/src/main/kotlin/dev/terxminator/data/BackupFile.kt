package dev.terxminator.data

import org.bouncycastle.crypto.generators.SCrypt
import java.io.EOFException
import java.io.FilterOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.security.GeneralSecurityException
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** La contraseña no abre el archivo, o el archivo está dañado: GCM no distingue un caso del otro. */
class WrongPasswordException : IOException("Contraseña incorrecta o archivo dañado")

/**
 * Archivo cifrado con una contraseña, que se escribe y se lee por partes, sin tenerlo entero en memoria.
 *
 * Cabecera (sin cifrar, pero autenticada en cada bloque): «TERXBAK» y la versión (8 bytes), el
 * algoritmo de derivación (1 = scrypt), log2(N), r y p (1 byte cada uno), la sal (16) y el prefijo de
 * los nonces (7). Después, bloques de [CHUNK] bytes cifrados con AES-256-GCM (el último, más corto o
 * vacío). Cada nonce es el prefijo, el número de bloque y una marca de último bloque: así se detecta
 * un archivo cortado, con bloques reordenados o mezclado con otro (formato STREAM, como en Tink).
 */
internal object BackupFile {
    private val MAGIC = "TERXBAK".toByteArray() + 1
    private const val SCRYPT = 1
    private const val SALT_SIZE = 16
    private const val PREFIX_SIZE = 7
    private const val TAG_SIZE = 16
    const val CHUNK = 64 * 1024
    private val HEADER_SIZE = MAGIC.size + 4 + SALT_SIZE + PREFIX_SIZE

    /** N = 2^15, r = 8: unos 32 MB de memoria y menos de un segundo en una tablet. */
    class Scrypt(val log2N: Int = 15, val r: Int = 8, val p: Int = 1)

    fun encrypt(out: OutputStream, password: CharArray, scrypt: Scrypt = Scrypt()): OutputStream {
        val random = SecureRandom()
        val salt = ByteArray(SALT_SIZE).also(random::nextBytes)
        val prefix = ByteArray(PREFIX_SIZE).also(random::nextBytes)
        val header = MAGIC + byteArrayOf(SCRYPT.toByte(), scrypt.log2N.toByte(), scrypt.r.toByte(), scrypt.p.toByte()) +
            salt + prefix
        out.write(header)
        return Encrypting(out, Chunks(derive(password, salt, scrypt), prefix, header))
    }

    /** Falla con [WrongPasswordException] al leer el primer bloque si la contraseña no es la buena. */
    fun decrypt(input: InputStream, password: CharArray): InputStream {
        val header = input.readExactly(HEADER_SIZE) ?: throw IOException("No es una copia de Terxminator")
        if (!header.copyOfRange(0, MAGIC.size).contentEquals(MAGIC)) {
            throw IOException("No es una copia de Terxminator, o es de una versión más nueva")
        }
        var at = MAGIC.size
        val kdf = header[at++].toInt()
        val scrypt = Scrypt(header[at++].toInt(), header[at++].toInt(), header[at++].toInt())
        // Límites: un archivo manipulado no debe poder pedir gigas de memoria.
        if (kdf != SCRYPT || scrypt.log2N !in 10..20 || scrypt.r !in 1..16 || scrypt.p !in 1..4) {
            throw IOException("Copia con parámetros no admitidos")
        }
        val salt = header.copyOfRange(at, at + SALT_SIZE)
        val prefix = header.copyOfRange(at + SALT_SIZE, HEADER_SIZE)
        return Decrypting(input, Chunks(derive(password, salt, scrypt), prefix, header))
    }

    private fun derive(password: CharArray, salt: ByteArray, scrypt: Scrypt): SecretKeySpec {
        val encoded = Charsets.UTF_8.encode(CharBuffer.wrap(password))
        val bytes = ByteArray(encoded.remaining()).also { encoded.get(it) }
        return try {
            SecretKeySpec(SCrypt.generate(bytes, salt, 1 shl scrypt.log2N, scrypt.r, scrypt.p, 32), "AES")
        } finally {
            bytes.fill(0)
            if (encoded.hasArray()) encoded.array().fill(0)
        }
    }

    private class Chunks(private val key: SecretKeySpec, private val prefix: ByteArray, private val header: ByteArray) {
        private var index = 0

        fun seal(plain: ByteArray, length: Int, last: Boolean): ByteArray =
            cipher(Cipher.ENCRYPT_MODE, last).doFinal(plain, 0, length)

        fun open(sealed: ByteArray, length: Int, last: Boolean): ByteArray = try {
            cipher(Cipher.DECRYPT_MODE, last).doFinal(sealed, 0, length)
        } catch (_: GeneralSecurityException) {
            throw WrongPasswordException()
        }

        private fun cipher(mode: Int, last: Boolean): Cipher {
            if (index == Int.MAX_VALUE) throw IOException("Copia demasiado grande")
            val nonce = ByteBuffer.allocate(12).put(prefix).putInt(index++).put(if (last) 1 else 0).array()
            return Cipher.getInstance("AES/GCM/NoPadding").apply {
                init(mode, key, GCMParameterSpec(TAG_SIZE * 8, nonce))
                updateAAD(header)
            }
        }
    }

    /** Guarda un bloque hasta saber si es el último: lo es el que queda al cerrar. */
    private class Encrypting(out: OutputStream, private val chunks: Chunks) : FilterOutputStream(out) {
        private val buffer = ByteArray(CHUNK)
        private var filled = 0
        private var closed = false

        override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)

        override fun write(b: ByteArray, off: Int, len: Int) {
            var offset = off
            var left = len
            while (left > 0) {
                if (filled == CHUNK) {
                    out.write(chunks.seal(buffer, filled, last = false))
                    filled = 0
                }
                val n = minOf(left, CHUNK - filled)
                System.arraycopy(b, offset, buffer, filled, n)
                filled += n
                offset += n
                left -= n
            }
        }

        override fun flush() = out.flush()

        override fun close() {
            if (closed) return
            closed = true
            try {
                out.write(chunks.seal(buffer, filled, last = true))
                buffer.fill(0)
                out.flush()
            } finally {
                out.close()
            }
        }
    }

    private class Decrypting(private val input: InputStream, private val chunks: Chunks) : InputStream() {
        private var plain = ByteArray(0)
        private var position = 0
        private var finished = false
        private val sealed = ByteArray(CHUNK + TAG_SIZE)

        /** Un byte leído de más para saber si el bloque actual era el último. */
        private var lookahead = -1

        override fun read(): Int {
            val one = ByteArray(1)
            return if (read(one, 0, 1) < 0) -1 else one[0].toInt() and 0xFF
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            while (position == plain.size) {
                if (finished) return -1
                next()
            }
            val n = minOf(len, plain.size - position)
            System.arraycopy(plain, position, b, off, n)
            position += n
            return n
        }

        private fun next() {
            var length = 0
            if (lookahead >= 0) sealed[length++] = lookahead.toByte()
            while (length < sealed.size) {
                val n = input.read(sealed, length, sealed.size - length)
                if (n < 0) break
                length += n
            }
            lookahead = if (length == sealed.size) input.read() else -1
            val last = lookahead < 0
            if (length < TAG_SIZE) throw EOFException("La copia está incompleta")
            plain = chunks.open(sealed, length, last)
            position = 0
            finished = last
        }

        override fun close() = input.close()
    }

    private fun InputStream.readExactly(size: Int): ByteArray? {
        val bytes = ByteArray(size)
        var read = 0
        while (read < size) {
            val n = read(bytes, read, size - read)
            if (n < 0) return null
            read += n
        }
        return bytes
    }
}
