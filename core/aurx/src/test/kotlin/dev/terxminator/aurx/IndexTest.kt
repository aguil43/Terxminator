package dev.terxminator.aurx

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class) // org.json de Android
@Config(sdk = [31])
class IndexTest {
    private fun parse(json: JSONObject) = parseIndex(json.toString().toByteArray())

    private fun rejected(bytes: ByteArray): String {
        val error = assertThrows(AurxException::class.java) { parseIndex(bytes) }
        assertEquals(Exit.ERROR, error.code)
        return error.message!!
    }

    private fun assertRejected(what: String, change: JSONObject.() -> Unit) {
        val entry = packageJson().apply(change)
        assertTrue(what, what in rejected(indexJson(1, entry).toString().toByteArray()))
    }

    private fun JSONObject.archive(key: String, value: Any) = getJSONObject("archive").put(key, value)

    @Test
    fun readsEveryField() {
        val index = parse(indexJson(7).put("desconocido", true))
        assertEquals("piloto", index.repository)
        assertEquals(7, index.serial)
        val entry = index.packages.single()
        assertEquals("mksh-utils", entry.name)
        assertEquals(6, entry.minApp)
        assertEquals(2048, entry.archive.size)
        assertEquals(mapOf("notas" to ".local/share/mksh-utils/notas.sh"), entry.commands)
    }

    @Test
    fun homepageAndCommandsAreOptionalAndAnUnknownTypeIsReadable() {
        val entry = packageJson().apply {
            remove("homepage")
            remove("commands")
            put("type", "otro_tipo")
        }
        val parsed = parse(indexJson(1, entry)).packages.single()
        assertNull(parsed.homepage)
        assertEquals(emptyMap<String, String>(), parsed.commands)
        assertEquals("otro_tipo", parsed.type)
    }

    @Test
    fun rejectsWhatIsNotAStrictJsonObject() {
        val good = indexJson().toString()
        listOf("", "[]", "hola", "{", "$good x").forEach { rejected(it.toByteArray()) }
        assertTrue("UTF-8" in rejected(byteArrayOf('{'.code.toByte(), 0xFF.toByte(), '}'.code.toByte())))
    }

    @Test
    fun anotherSchemaAsksForANewerVersion() {
        assertTrue("actualiza Terxminator" in rejected(indexJson().put("schema", 2).toString().toByteArray()))
    }

    @Test
    fun topLevelFieldsAreRequiredAndTyped() {
        for (key in listOf("schema", "repository", "serial", "generated", "packages")) {
            assertTrue(key, key in rejected(indexJson().apply { remove(key) }.toString().toByteArray()))
        }
        for ((key, value) in listOf<Pair<String, Any>>(
            "serial" to "1", "serial" to 0, "serial" to 1.5, "generated" to "ayer", "repository" to "Con Espacios",
            "packages" to JSONObject(),
        )) {
            assertTrue("$key $value", key in rejected(indexJson().put(key, value).toString().toByteArray()))
        }
    }

    @Test
    fun rejectsRepeatedPackages() {
        assertTrue("repetidos" in rejected(indexJson(1, packageJson(), packageJson()).toString().toByteArray()))
    }

    @Test
    fun packageFieldsAreRequired() {
        for (key in listOf("name", "version", "revision", "type", "summary", "license", "min_app", "archive")) {
            assertRejected(key) { remove(key) }
        }
        for (key in listOf("path", "sha256", "size", "installed_size")) {
            assertRejected(key) { getJSONObject("archive").remove(key) }
        }
    }

    @Test
    fun namesAreRestricted() {
        for (name in listOf("Mayus", "-a", ".oculto", "a/b", "a b", "ñ", "a".repeat(65))) {
            assertRejected("name") { put("name", name) }
            assertRejected("commands") { put("commands", JSONObject().put(name, "x")) }
        }
    }

    @Test
    fun pathsStayRelative() {
        for (path in listOf("/etc/x", "../x", "a/../b", "a//b", "./a", "a/", "a\\b", "a\u0000b")) {
            assertRejected("path") { archive("path", path) }
            assertRejected("commands") { put("commands", JSONObject().put("notas", path)) }
        }
    }

    @Test
    fun hashAndSizesAreBounded() {
        assertRejected("sha256") { archive("sha256", "A".repeat(64)) }
        assertRejected("sha256") { archive("sha256", "a".repeat(63)) }
        assertRejected("size") { archive("size", 0) }
        assertRejected("size") { archive("size", 50L * 1024 * 1024 + 1) }
        assertRejected("installed_size") { archive("installed_size", 200L * 1024 * 1024 + 1) }
        assertRejected("size") { archive("size", "2048") }
        assertRejected("revision") { put("revision", -1) }
    }

    @Test
    fun textsCannotCarryTerminalEscapes() {
        for (text in listOf("a\u001b[2Jb", "a\nb", "a\u202Eb", "a\u009Bb")) {
            assertRejected("summary") { put("summary", text) }
            assertRejected("homepage") { put("homepage", "https://$text") }
        }
    }

    @Test
    fun licenseVersionAndHomepage() {
        assertRejected("license") { put("license", "la que sea") }
        assertRejected("license") { put("license", 1) }
        assertRejected("version") { put("version", "1 0") }
        assertRejected("homepage") { put("homepage", "file:///etc") }
    }
}
