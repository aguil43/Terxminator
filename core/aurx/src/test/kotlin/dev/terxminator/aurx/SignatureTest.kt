package dev.terxminator.aurx

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.Base64

class SignatureTest {
    private val key = TestKey()
    private val data = "{\"schema\":1}\n".toByteArray()

    private fun rejected(block: () -> Unit): String {
        val error = assertThrows(AurxException::class.java) { block() }
        assertEquals(Exit.UNTRUSTED, error.code)
        return error.message!!
    }

    private fun verify(signature: String, content: ByteArray = data, vararg keys: TestKey = arrayOf(key)) =
        verifyIndex(content, signature, keys.map { PublicKey.parse(it.line) })

    @Test
    fun acceptsTheSignatureOfATrustedKeyAlsoAmongSeveral() {
        verify(key.sign(data))
        verify(key.sign(data), data, TestKey(), key)
    }

    @Test
    fun aSingleChangedByteBreaksIt() {
        val signature = key.sign(data)
        val changed = data.clone().also { it[2] = 'S'.code.toByte() }
        assertTrue("no es válida" in rejected { verify(signature, changed) })
    }

    @Test
    fun anotherKeyIsNotTrusted() {
        assertTrue("no es de confianza" in rejected { verify(TestKey().sign(data)) })
        rejected { verifyIndex(data, key.sign(data), emptyList()) }
    }

    @Test
    fun theIdOfATrustedKeyDoesNotHelpASignatureOfAnother() {
        val (type, _, signature) = TestKey().sign(data).trim().split(' ')
        assertTrue("no es válida" in rejected { verify("$type ${key.id} $signature") })
    }

    @Test
    fun aKeyWhoseIdDoesNotMatchItsContentIsRejected() {
        val (type, _, bytes) = key.line.trim().split(' ')
        assertTrue("identificador" in rejected { PublicKey.parse("$type ${"0".repeat(16)} $bytes") })
    }

    @Test
    fun malformedSignaturesAndKeys() {
        val (_, id, signature) = key.sign(data).trim().split(' ')
        val short = Base64.getEncoder().encodeToString(ByteArray(10))
        listOf(
            "", "hola", "aurx-sig-v2 $id $signature", "aurx-sig-v1 $id", "aurx-sig-v1 $id $signature extra",
            "aurx-sig-v1 $id %%%", "aurx-sig-v1 $id $short", "aurx-sig-v1 $id $signature\notra",
        ).forEach { rejected { verify(it) } }
        rejected { PublicKey.parse("aurx-key-v1 $id $short") }
        rejected { PublicKey.parse(key.sign(data)) }
    }

    @get:Rule val folder = TemporaryFolder()

    /** firmar.py firma con openssl: la app tiene que entender esas firmas. */
    @Test
    fun verifiesWhatOpensslSigns() {
        fun openssl(vararg args: String) = assertEquals(
            0,
            ProcessBuilder("openssl", *args).directory(folder.root).redirectErrorStream(true)
                .start().apply { inputStream.readBytes() }.waitFor(),
        )
        File(folder.root, "data").writeBytes(data)
        openssl("genpkey", "-algorithm", "ed25519", "-out", "key.pem")
        openssl("pkey", "-in", "key.pem", "-pubout", "-outform", "DER", "-out", "pub.der")
        openssl("pkeyutl", "-sign", "-rawin", "-inkey", "key.pem", "-in", "data", "-out", "sig")
        val public = File(folder.root, "pub.der").readBytes().takeLast(32).toByteArray()
        val id = keyId(public)
        val encoder = Base64.getEncoder()
        verifyIndex(
            data,
            "aurx-sig-v1 $id ${encoder.encodeToString(File(folder.root, "sig").readBytes())}\n",
            listOf(PublicKey.parse("aurx-key-v1 $id ${encoder.encodeToString(public)}\n")),
        )
    }
}
