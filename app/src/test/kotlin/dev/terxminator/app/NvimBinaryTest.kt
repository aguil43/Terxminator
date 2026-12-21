package dev.terxminator.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest

/**
 * El Neovim que va en el APK (tools/nvim/build.sh): que Android pueda cargarlo y que sea el que dice
 * la suma guardada junto al script.
 */
class NvimBinaryTest {
    private val file = File("src/main/jniLibs/arm64-v8a/libnvim.so")
    private val elf by lazy { Elf(file.readBytes()) }

    @Test
    fun isTheBinaryTheBuildScriptProduced() {
        val expected = File("../tools/nvim/libnvim.so.sha256").readText().substringBefore(' ')
        val actual = MessageDigest.getInstance("SHA-256").digest(file.readBytes()).joinToString("") { "%02x".format(it) }
        assertEquals(expected, actual)
    }

    @Test
    fun isAnArm64ExecutableForTheAndroidLinker() {
        assertEquals(ET_DYN, elf.type) // PIE: Android no ejecuta otra cosa
        assertEquals(EM_AARCH64, elf.machine)
        assertEquals("/system/bin/linker64", elf.interpreter)
    }

    @Test
    fun itsSegmentsAreAlignedTo16Kb() {
        val loads = elf.segments.filter { it.type == PT_LOAD }
        assertTrue(loads.isNotEmpty())
        loads.forEach { assertTrue("p_align ${it.align}", it.align >= 16_384 && it.align % 16_384 == 0L) }
    }

    @Test
    fun needsOnlyLibrariesThatAndroidHas() {
        assertEquals(setOf("libc.so", "libm.so", "libdl.so"), elf.needed.toSet())
    }

    @Test
    fun hasNoDebugSymbols() {
        assertTrue(elf.sectionNames.none { it == ".symtab" || it.startsWith(".debug") })
    }

    private class Segment(val type: Int, val offset: Long, val vaddr: Long, val fileSize: Long, val align: Long)

    /** Lo justo de un ELF64 little-endian para estas comprobaciones. */
    private class Elf(private val bytes: ByteArray) {
        private val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)

        init {
            check(bytes[0] == 0x7f.toByte() && String(bytes, 1, 3) == "ELF") { "no es un ELF" }
            check(bytes[4] == 2.toByte() && bytes[5] == 1.toByte()) { "no es ELF64 little-endian" }
        }

        val type = buf.getShort(16).toInt()
        val machine = buf.getShort(18).toInt()

        val segments = (0 until buf.getShort(56).toInt()).map {
            val at = buf.getLong(32).toInt() + it * buf.getShort(54).toInt()
            Segment(buf.getInt(at), buf.getLong(at + 8), buf.getLong(at + 16), buf.getLong(at + 32), buf.getLong(at + 48))
        }

        val interpreter = segments.single { it.type == PT_INTERP }.let { cString(it.offset.toInt()) }

        val needed: List<String> = run {
            val dynamic = segments.single { it.type == PT_DYNAMIC }
            val entries = (0 until (dynamic.fileSize / 16).toInt()).map {
                val at = dynamic.offset.toInt() + it * 16
                buf.getLong(at) to buf.getLong(at + 8)
            }.takeWhile { it.first != 0L }
            val strtab = fileOffset(entries.single { it.first == DT_STRTAB }.second)
            entries.filter { it.first == DT_NEEDED }.map { cString((strtab + it.second).toInt()) }
        }

        val sectionNames: List<String> = run {
            val at = buf.getLong(40).toInt()
            val size = buf.getShort(58).toInt()
            val count = buf.getShort(60).toInt()
            val names = buf.getLong(at + buf.getShort(62).toInt() * size + 24).toInt()
            (0 until count).map { cString(names + buf.getInt(at + it * size)) }
        }

        private fun fileOffset(vaddr: Long): Long {
            val load = segments.single { it.type == PT_LOAD && vaddr >= it.vaddr && vaddr < it.vaddr + it.fileSize }
            return vaddr - load.vaddr + load.offset
        }

        private fun cString(at: Int): String {
            var end = at
            while (bytes[end] != 0.toByte()) end++
            return String(bytes, at, end - at)
        }
    }

    private companion object {
        const val ET_DYN = 3
        const val EM_AARCH64 = 183
        const val PT_LOAD = 1
        const val PT_DYNAMIC = 2
        const val PT_INTERP = 3
        const val DT_NEEDED = 1L
        const val DT_STRTAB = 5L
    }
}
