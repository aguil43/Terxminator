package dev.terxminator.aurx

import org.bouncycastle.crypto.params.Ed25519PrivateKeyParameters
import org.bouncycastle.crypto.signers.Ed25519Signer
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.io.InputStream
import java.security.SecureRandom
import java.util.Base64

/** Archivos de donde diga [openFile]. */
class BundledSource(private val openFile: (String) -> InputStream) : PackageSource {
    override fun open(path: String, max: Long) = openFile(path)
}

/** Una llave de usar y tirar. */
class TestKey {
    private val private = Ed25519PrivateKeyParameters(SecureRandom())
    private val public = private.generatePublicKey().encoded
    val id = keyId(public)
    val line = "aurx-key-v1 $id ${base64(public)}\n"

    fun sign(data: ByteArray): String {
        val signature = Ed25519Signer().run {
            init(true, private)
            update(data, 0, data.size)
            generateSignature()
        }
        return "aurx-sig-v1 $id ${base64(signature)}\n"
    }

    private fun base64(bytes: ByteArray) = Base64.getEncoder().encodeToString(bytes)
}

fun packageJson(name: String = "mksh-utils", summary: String = "Notas y extracción") = JSONObject()
    .put("name", name).put("version", "1.0.0").put("revision", 1).put("type", HOME_OVERLAY)
    .put("summary", summary).put("license", "MIT").put("homepage", "https://example.org").put("min_app", 6)
    .put(
        "archive",
        JSONObject().put("path", "packages/$name-1.0.0-1.zip").put("sha256", "a".repeat(64))
            .put("size", 2048).put("installed_size", 4096),
    )
    .put("commands", JSONObject().put("notas", ".local/share/$name/notas.sh"))

fun indexJson(serial: Long = 1, vararg packages: JSONObject = arrayOf(packageJson())) = JSONObject()
    .put("schema", 1).put("repository", "piloto").put("serial", serial).put("generated", "2026-12-22T00:00:00Z")
    .put("packages", JSONArray(packages.toList()))

/** Deja index.json y su firma en [folder] y devuelve el índice. */
fun writeSigned(folder: File, key: TestKey, content: String = indexJson().toString()): File {
    folder.mkdirs()
    val index = File(folder, "index.json")
    index.writeText(content)
    File(folder, "index.json.sig").writeText(key.sign(index.readBytes()))
    return index
}

/** Recoge lo que escribe un comando. */
class RecordingIo(override val interactive: Boolean = true, private val answer: () -> String = { "" }) : AurxIo {
    val out = StringBuilder()
    val err = StringBuilder()
    override fun out(text: String) { out.appendLine(text) }
    override fun err(text: String) { err.appendLine(text) }
    var questions = 0
        private set
    override fun ask(question: String): String {
        questions++
        return answer()
    }
    override fun checkCancelled() = Unit
    val status = mutableListOf<String>()
    override fun status(text: String) { status += text }
}

/** Tramas del protocolo, como las escribe el cliente. */
fun frames(vararg frames: Pair<Char, String>): ByteArray {
    val bytes = ByteArrayOutputStream()
    DataOutputStream(bytes).run {
        frames.forEach { (type, text) ->
            writeByte(type.code)
            writeInt(text.toByteArray().size)
            write(text.toByteArray())
        }
    }
    return bytes.toByteArray()
}

/** Una petición completa con esos argumentos. */
fun request(vararg args: String) = PREFACE.toByteArray() +
    frames('D' to "/casa", 'T' to "1", *args.map { 'A' to it }.toTypedArray(), 'G' to "")
