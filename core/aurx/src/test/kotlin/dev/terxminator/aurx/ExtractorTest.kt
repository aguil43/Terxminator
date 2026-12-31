package dev.terxminator.aurx

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.File
import java.security.MessageDigest

class ExtractorTest {
    @get:Rule val folder = TemporaryFolder()

    private fun file(name: String, text: String = "x") = ZipItem(name, text.toByteArray())

    private var attempt = 0

    private fun extract(
        bytes: ByteArray,
        installed: Long,
        size: Long = bytes.size.toLong(),
        sha256: String = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) },
        commands: Map<String, String> = emptyMap(),
        max: Long = MAX_EXTRACTED,
        type: String = HOME_OVERLAY,
    ): Pair<File, List<Payload>> {
        val staging = File(folder.root, "staging-${attempt++}")
        val entry = PackageEntry(
            "p", "1", 1, type, "p", "MIT", null, 1, Archive("p.zip", sha256, size, installed), commands,
        )
        return staging to extractPackage(BundledSource { ByteArrayInputStream(bytes) }, entry, staging, {}, max)
    }

    private fun rejects(message: String, bytes: ByteArray, installed: Long = 1, code: Int = Exit.ERROR, block: (() -> Unit)? = null) {
        try {
            if (block != null) block() else extract(bytes, installed)
            fail("se aceptó: $message")
        } catch (e: AurxException) {
            assertTrue(e.message, message in e.message!!)
            assertEquals(e.message, code, e.code)
        }
    }

    private fun rejects(message: String, vararg items: ZipItem, installed: Long = items.sumOf { it.data.size.toLong() }) =
        rejects(message, zip(items.toList()), maxOf(installed, 1))

    @Test
    fun extractsStoredAndCompressedFiles() {
        val long = "línea\n".repeat(20_000)
        val items = listOf(file("home/.config/a/uno", long), ZipItem("home/dos", "dos".toByteArray(), method = 0), file("home/vacio", ""))
        val (staging, payloads) = extract(zip(items), long.toByteArray().size + 3L, commands = mapOf("uno" to ".config/a/uno"))
        assertEquals(listOf(".config/a/uno", "dos", "vacio"), payloads.map { it.path })
        assertEquals(long, File(staging, payloads[0].staged).readText())
        assertEquals("dos", File(staging, payloads[1].staged).readText())
        assertEquals(0L, payloads[2].size)
    }

    @Test
    fun sizeAndHashMustMatchTheIndex() {
        val bytes = zip(listOf(file("home/a")))
        rejects("tamaño", bytes, code = Exit.UNTRUSTED) { extract(bytes, 1, size = bytes.size - 1L) }
        rejects("tamaño", bytes, code = Exit.UNTRUSTED) { extract(bytes, 1, size = bytes.size + 1L) }
        rejects("SHA-256", bytes, code = Exit.UNTRUSTED) { extract(bytes, 1, sha256 = "0".repeat(64)) }
    }

    @Test
    fun rejectsNamesThatLeaveHomeOrAreAmbiguous() {
        for (name in listOf(
            "a", "home/", "/home/a", "home/../a", "home/a/../../b", "home//a", "home/./a", "home/a\\b", "home/a\u0000b",
            "home/a\nb", "home/a\u202eb", "otra/a",
        )) {
            rejects(if (name.endsWith("/")) "carpeta" else "no permitido", file(name))
        }
        rejects("UTF-8", ZipItem("", "x".toByteArray(), rawName = byteArrayOf(0x68, 0xff.toByte())))
        rejects("repite", file("home/a"), file("home/a"))
        rejects("a la vez archivo y carpeta", file("home/a/b/c"), file("home/a"))
    }

    @Test
    fun rejectsReservedPlaces() {
        for (path in listOf(
            ".ssh/authorized_keys", ".ssh", ".local/bin/ls", ".local/bin", ".local/state/aurx/installed.json", ".local",
            ".local/state",
        )) {
            rejects("reservado", file("home/$path"))
        }
        extract(zip(listOf(file("home/.sshx"), file("home/.local/share/x"))), 2)
    }

    @Test
    fun rejectsEverythingThatIsNotARegularFile() {
        for (mode in listOf(0xa1ff /* enlace */, 0x11a4 /* tubería */, 0x41ed /* carpeta */, 0x21a4, 0xc1a4)) {
            rejects("no son archivos", ZipItem("home/a", "x".toByteArray(), mode = mode))
        }
        rejects("carpeta", ZipItem("home/a", "x".toByteArray(), dos = 0x10))
        rejects("cifrado", ZipItem("home/a", "x".toByteArray(), flags = 1))
        rejects("compresión", ZipItem("home/a", "x".toByteArray(), method = 12))
    }

    @Test
    fun countsTheRealBytes() {
        val big = ZipItem("home/a", ByteArray(100_000), declaredSize = 10)
        rejects("más de lo que dice", big, installed = 10)
        rejects("tamaño instalado", file("home/a", "xx"), installed = 3)
        rejects("más de lo que dice", file("home/a", "xx"), installed = 1)
        rejects("datos dañados", ZipItem("home/a", "xx".toByteArray(), declaredSize = 3), installed = 2)
        rejects("datos dañados", ZipItem("home/a", "x".toByteArray(), crc = 1))
        val bytes = zip(listOf(file("home/a", "123456"), file("home/b", "123456")))
        rejects("máximo", bytes) { extract(bytes, 12, max = 11) }
    }

    @Test
    fun rejectsBinariesAndTooManyEntries() {
        rejects("su tipo no lo permite", ZipItem("home/a", elf()))
        rejects("su tipo no lo permite", ZipItem("home/a", byteArrayOf(0x7f, 0x45, 0x4c, 0x46, 2)))
        extract(zip(listOf(ZipItem("home/a", byteArrayOf(0x7f, 0x45, 0x4c)))), 3)
        rejects("demasiadas", zip(List(10_001) { ZipItem("home/$it", method = 0) }))
    }

    private fun elf(bits: Int = 2, order: Int = 1, type: Int = 3, machine: Int = 183) = ByteArray(64).also {
        byteArrayOf(0x7f, 0x45, 0x4c, 0x46, bits.toByte(), order.toByte(), 1).copyInto(it)
        it[16] = type.toByte()
        it[18] = machine.toByte()
    }

    @Test
    fun nativePackagesOnlyBringArm64Programs() {
        fun native(bytes: ByteArray) = zip(listOf(ZipItem("home/a", bytes), file("home/b", "texto")))
            .let { extract(it, bytes.size + 5L, type = NATIVE_OVERLAY) }
        assertEquals(listOf("a", "b"), native(elf()).second.map { it.path })
        for (bad in listOf(
            elf(bits = 1), elf(order = 2), elf(type = 2), elf(type = 1), elf(machine = 62), elf().copyOf(19), elf().copyOf(4),
        )) {
            rejects("no es un programa para arm64", bad) { native(bad) }
        }
    }

    @Test
    fun rejectsBrokenArchives() {
        val good = zip(listOf(file("home/a", "hola hola")))
        rejects("no es un ZIP", "no es un zip, ni de lejos".toByteArray())
        rejects("no es un ZIP", ByteArray(0))
        rejects("no es un ZIP", good.copyOf(good.size - 1))
        rejects("mal situado", byteArrayOf(0) + good)
        rejects("dañad", good.copyOf().also { it[36] = 7 }, installed = 9) // los datos comprimidos
        rejects("cabecera", good.copyOf().also { it[0] = 0 })
    }

    @Test
    fun everyCommandNeedsItsFile() {
        val bytes = zip(listOf(file("home/a")))
        rejects("archivo del comando", bytes) { extract(bytes, 1, commands = mapOf("c" to "b")) }
    }
}
