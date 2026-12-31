package dev.terxminator.aurx

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import org.json.JSONTokener
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.time.Instant
import java.time.format.DateTimeParseException

class Index(val repository: String, val serial: Long, val generated: String, val packages: List<PackageEntry>)

class PackageEntry(
    val name: String,
    val version: String,
    val revision: Long,
    val type: String,
    val summary: String,
    val license: String,
    val homepage: String?,
    /** versionCode mínimo de Terxminator. */
    val minApp: Long,
    val archive: Archive,
    /** Nombre del comando → archivo, relativo a `~`. */
    val commands: Map<String, String>,
)

class Archive(val path: String, val sha256: String, val size: Long, val installedSize: Long)

/** Archivos y scripts bajo `~`. */
const val HOME_OVERLAY = "home_overlay"

/** Lo mismo, y además programas para arm64. Las versiones anteriores a la 1.6.0 lo listan, pero no lo instalan. */
const val NATIVE_OVERLAY = "native_overlay"

/** Los tipos que instala esta versión. */
internal val INSTALLABLE = setOf(HOME_OVERLAY, NATIVE_OVERLAY)

private const val SCHEMA = 1L
private const val MAX_SIZE = 50L * 1024 * 1024
private const val MAX_INSTALLED_SIZE = 200L * 1024 * 1024
private val TYPE = Regex("[a-z0-9_]{1,32}")

/**
 * Lee un index.json ya verificado. Exige tipos exactos y todos los campos obligatorios; ignora los que no
 * conoce. Los mensajes no repiten valores del archivo.
 */
fun parseIndex(bytes: ByteArray): Index {
    val root = try {
        val tokener = JSONTokener(Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString())
        val value = tokener.nextValue() as? JSONObject ?: invalid("no es un objeto JSON")
        if (tokener.nextClean() != '\u0000') invalid("sobra texto al final")
        value
    } catch (_: JSONException) {
        invalid("no es JSON")
    } catch (_: CharacterCodingException) {
        invalid("no es UTF-8")
    }
    val fields = Fields(root, "", ::invalid)
    if (fields.number("schema") != SCHEMA) {
        invalid("usa un formato que esta versión no entiende; actualiza Terxminator")
    }
    val generated = fields.text("generated", 40)
    try {
        Instant.parse(generated)
    } catch (_: DateTimeParseException) {
        fields.wrong("generated")
    }
    val list = fields.required("packages") as? JSONArray ?: fields.wrong("packages")
    val packages = (0 until list.length()).map {
        parsePackage(Fields(list.opt(it) as? JSONObject ?: fields.wrong("packages"), "packages[$it].", ::invalid))
    }
    if (packages.distinctBy { it.name }.size != packages.size) invalid("hay paquetes repetidos")
    return Index(fields.name("repository"), fields.number("serial"), generated, packages)
}

private fun parsePackage(fields: Fields): PackageEntry {
    val version = fields.text("version", 64)
    if (!Rules.isVersion(version)) fields.wrong("version")
    val type = fields.text("type", 32)
    if (!TYPE.matches(type)) fields.wrong("type")
    val license = fields.text("license", 256)
    if (!Spdx.isValid(license)) fields.wrong("license")
    val homepage = if (fields.has("homepage")) fields.text("homepage", 512) else null
    if (homepage != null && !homepage.startsWith("https://") && !homepage.startsWith("http://")) fields.wrong("homepage")

    val inner = fields.child("archive")
    val path = inner.text("path", 255)
    if (!Rules.isRelativePath(path)) inner.wrong("path")
    val sha256 = inner.text("sha256", 64)
    if (!Rules.isSha256(sha256)) inner.wrong("sha256")
    val archive = Archive(path, sha256, inner.number("size", MAX_SIZE), inner.number("installed_size", MAX_INSTALLED_SIZE))

    val commands = if (!fields.has("commands")) {
        emptyMap()
    } else {
        val map = fields.child("commands")
        map.keys().associateWith {
            if (!Rules.isName(it)) fields.wrong("commands")
            map.text(it, 255).also { target -> if (!Rules.isRelativePath(target)) fields.wrong("commands") }
        }
    }
    return PackageEntry(
        fields.name("name"), version, fields.number("revision", Int.MAX_VALUE.toLong()), type,
        fields.text("summary", 200), license, homepage, fields.number("min_app", Int.MAX_VALUE.toLong()),
        archive, commands,
    )
}

/** Campos de un objeto JSON, sin las conversiones automáticas de org.json. [invalid] rechaza el archivo. */
internal class Fields(private val json: JSONObject, private val where: String, private val invalid: (String) -> Nothing) {
    fun has(key: String) = json.has(key)

    fun keys(): List<String> = json.keys().asSequence().toList()

    fun required(key: String): Any = json.opt(key) ?: invalid("falta $where$key")

    fun wrong(key: String): Nothing = invalid("$where$key no es válido")

    fun text(key: String, max: Int): String {
        val value = required(key) as? String ?: wrong(key)
        if (value.isBlank() || value.length > max || Rules.hasControls(value)) wrong(key)
        return value
    }

    fun name(key: String) = text(key, 64).also { if (!Rules.isName(it)) wrong(key) }

    /** Entero entre [min] y [max]. */
    fun number(key: String, max: Long = Long.MAX_VALUE, min: Long = 1): Long {
        val value = required(key)
        if (value !is Int && value !is Long) wrong(key)
        return (value as Number).toLong().also { if (it < min || it > max) wrong(key) }
    }

    fun child(key: String) = item(required(key) as? JSONObject ?: wrong(key), "$key.")

    /** Los campos de [value], que está dentro de este objeto. */
    fun item(value: JSONObject, name: String) = Fields(value, "$where$name", invalid)
}

private fun invalid(reason: String): Nothing = throw AurxException(Exit.ERROR, "Índice no válido: $reason")
