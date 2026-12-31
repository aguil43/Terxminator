package dev.terxminator.aurx

import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.File
import java.io.FileNotFoundException
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.CharacterCodingException
import java.security.MessageDigest
import java.util.zip.CRC32
import java.util.zip.DataFormatException
import java.util.zip.Inflater

/** Un archivo del paquete ya extraído: [path] es su sitio en `~`; [staged], dónde está en staging. */
internal class Payload(val path: String, val sha256: String, val size: Long, val staged: String)

private const val PREFIX = "home/"
private const val MAX_ENTRIES = 10_000
internal const val MAX_EXTRACTED = 200L * 1024 * 1024
private val ELF = byteArrayOf(0x7f, 'E'.code.toByte(), 'L'.code.toByte(), 'F'.code.toByte())

/** Lo que se mira de cada archivo: hasta e_machine, en la cabecera de un ELF. */
private const val ELF_HEADER = 20

/**
 * Deja en `[staging]/new` los archivos del paquete [entry], después de comprobarlo: el tamaño y el hash son
 * los de una copia propia, que es la que se abre. El ZIP se lee aquí, sin java.util.zip.ZipFile, porque hace
 * falta el modo Unix del directorio central y que no haya dos lectores que puedan entender cosas distintas.
 */
internal fun extractPackage(
    source: PackageSource,
    entry: PackageEntry,
    staging: File,
    checkCancelled: () -> Unit,
    maxExtracted: Long = MAX_EXTRACTED,
    downloaded: (Long) -> Unit = {},
): List<Payload> {
    staging.mkdirs()
    val copy = File(staging, "package.zip")
    download(source, entry.archive, copy, checkCancelled, downloaded)
    val payloads = RandomAccessFile(copy, "r").use { zip ->
        try {
            val members = readDirectory(zip)
            checkNames(members)
            val output = File(staging, "new").apply { mkdirs() }
            var left = minOf(entry.archive.installedSize, maxExtracted)
            members.mapIndexed { number, member ->
                checkCancelled()
                val file = File(output, number.toString())
                val payload = extract(zip, member, file, left, "new/$number", entry.type == NATIVE_OVERLAY)
                left -= payload.size
                payload
            }
        } catch (_: EOFException) {
            bad("está truncado")
        } catch (_: DataFormatException) {
            bad("tiene datos dañados")
        }
    }
    if (payloads.sumOf { it.size } != entry.archive.installedSize) bad("su tamaño instalado no es el que dice el índice")
    val paths = payloads.mapTo(HashSet()) { it.path }
    entry.commands.forEach { (name, target) -> if (target !in paths) bad("falta el archivo del comando $name") }
    return payloads
}

private fun download(
    source: PackageSource,
    archive: Archive,
    copy: File,
    checkCancelled: () -> Unit,
    downloaded: (Long) -> Unit,
) {
    fun wrongSize(): Nothing = throw AurxException(Exit.UNTRUSTED, "El paquete no tiene el tamaño que dice el índice")
    val input = try {
        source.open(archive.path, archive.size)
    } catch (_: FileNotFoundException) {
        throw AurxException(Exit.ERROR, "No se encuentra el paquete: ${archive.path}")
    } catch (_: TooLarge) {
        wrongSize()
    }
    var total = 0L
    input.use {
        copy.outputStream().use { output ->
            val buffer = ByteArray(65536)
            while (total <= archive.size) {
                checkCancelled()
                val count = input.read(buffer)
                if (count < 0) break
                total += count
                output.write(buffer, 0, count)
                downloaded(total)
            }
        }
    }
    if (total != archive.size) wrongSize()
    val digest = MessageDigest.getInstance("SHA-256")
    copy.inputStream().use { stored ->
        val buffer = ByteArray(65536)
        while (true) {
            val count = stored.read(buffer)
            if (count < 0) break
            digest.update(buffer, 0, count)
        }
    }
    if (digest.digest().joinToString("") { "%02x".format(it) } != archive.sha256) {
        throw AurxException(Exit.UNTRUSTED, "El SHA-256 del paquete no es el que dice el índice")
    }
}

private class Member(val name: String, val method: Int, val crc: Long, val packed: Long, val size: Long, val offset: Long)

private fun RandomAccessFile.block(at: Long, size: Int): ByteBuffer {
    if (at < 0 || at + size > length()) bad("está truncado")
    val bytes = ByteArray(size)
    seek(at)
    readFully(bytes)
    return ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
}

private fun ByteBuffer.u16(at: Int) = getShort(at).toInt() and 0xffff

private fun ByteBuffer.u32(at: Int) = getInt(at).toLong() and 0xffffffffL

/** Las entradas del directorio central, ya comprobado su tipo. */
private fun readDirectory(zip: RandomAccessFile): List<Member> {
    // El registro final está al final, seguido solo de un comentario de 64 KB como mucho.
    val tail = minOf(zip.length(), 22L + 0xffff).toInt()
    val end = zip.block(zip.length() - tail, tail)
    val at = (tail - 22 downTo 0).firstOrNull { end.u32(it) == 0x06054b50L && end.u16(it + 20) == tail - it - 22 }
        ?: bad("no es un ZIP")
    val count = end.u16(at + 10)
    val size = end.u32(at + 12)
    val start = end.u32(at + 16)
    if (end.u16(at + 4) != 0 || end.u16(at + 6) != 0 || end.u16(at + 8) != count) bad("está partido en varios")
    if (count == 0xffff || count > MAX_ENTRIES) bad("tiene demasiadas entradas")
    if (start + size != zip.length() - tail + at || size > 16 * 1024 * 1024) bad("tiene el directorio mal situado")

    val directory = zip.block(start, size.toInt())
    var next = 0
    val members = (0 until count).map {
        if (next + 46 > size || directory.u32(next) != 0x02014b50L) bad("tiene el directorio dañado")
        val nameSize = directory.u16(next + 28)
        val following = next + 46 + nameSize + directory.u16(next + 30) + directory.u16(next + 32)
        if (following > size) bad("tiene el directorio dañado")
        val name = try {
            Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(directory.array(), next + 46, nameSize)).toString()
        } catch (_: CharacterCodingException) {
            bad("tiene un nombre que no es UTF-8")
        }
        val attributes = directory.u32(next + 38)
        val type = (attributes shr 16).toInt() and 0xf000
        if (type != 0 && type != 0x8000) bad("contiene enlaces u otras cosas que no son archivos")
        if (name.endsWith("/") || attributes and 0x10 != 0L) bad("contiene entradas de carpeta")
        if (directory.u16(next + 8) and 1 != 0) bad("está cifrado")
        val method = directory.u16(next + 10)
        if (method != 0 && method != 8) bad("usa una compresión desconocida")
        val member = Member(
            name, method, directory.u32(next + 16), directory.u32(next + 20), directory.u32(next + 24),
            directory.u32(next + 42),
        )
        next = following
        member
    }
    if (next.toLong() != size) bad("tiene el directorio dañado")
    return members
}

private fun checkNames(members: List<Member>) {
    val names = HashSet<String>()
    for (member in members) {
        // La regla excluye rutas absolutas, «..», «\», NUL y controles.
        if (!member.name.startsWith(PREFIX) || !Rules.isRelativePath(member.name)) {
            bad("tiene un nombre de archivo no permitido")
        }
        val path = member.name.removePrefix(PREFIX)
        if (Rules.isReserved(path)) bad("toca un sitio reservado: ~/$path")
        if (!names.add(path)) bad("repite ~/$path")
    }
    for (path in names) {
        var folder = path.substringBeforeLast('/', "")
        while (folder.isNotEmpty()) {
            if (folder in names) bad("~/$folder es a la vez archivo y carpeta")
            folder = folder.substringBeforeLast('/', "")
        }
    }
}

/**
 * Extrae [member] a [file] sin pasar de [limit] bytes reales, digan lo que digan las cabeceras. [programs]
 * dice si el paquete puede traer programas.
 */
private fun extract(
    zip: RandomAccessFile,
    member: Member,
    file: File,
    limit: Long,
    staged: String,
    programs: Boolean,
): Payload {
    val path = member.name.removePrefix(PREFIX)
    val header = zip.block(member.offset, 30)
    if (header.u32(0) != 0x04034b50L) bad("tiene una cabecera dañada")
    zip.seek(member.offset + 30 + header.u16(26) + header.u16(28))

    val digest = MessageDigest.getInstance("SHA-256")
    val crc = CRC32()
    val start = ByteArrayOutputStream()
    var size = 0L
    FileOutputStream(file).use { output ->
        fun write(bytes: ByteArray, count: Int) {
            size += count
            if (size > limit) bad("ocupa más de lo que dice el índice o del máximo permitido")
            if (start.size() < ELF_HEADER) start.write(bytes, 0, minOf(count, ELF_HEADER - start.size()))
            digest.update(bytes, 0, count)
            crc.update(bytes, 0, count)
            output.write(bytes, 0, count)
        }
        var packed = member.packed
        val input = ByteArray(65536)
        fun fill(): Int {
            val count = minOf(packed, input.size.toLong()).toInt()
            zip.readFully(input, 0, count)
            packed -= count
            return count
        }
        if (member.method == 0) {
            while (packed > 0) write(input, fill())
        } else {
            val inflater = Inflater(true)
            try {
                val buffer = ByteArray(65536)
                var padded = false
                while (!inflater.finished()) {
                    if (inflater.needsInput()) {
                        val count = fill()
                        if (count > 0) {
                            inflater.setInput(input, 0, count)
                        } else {
                            // Sin cabecera zlib, Inflater puede pedir un byte más al final.
                            if (padded) bad("tiene datos truncados")
                            padded = true
                            inflater.setInput(ByteArray(1))
                        }
                    }
                    val count = inflater.inflate(buffer)
                    if (count == 0 && inflater.needsDictionary()) bad("tiene datos dañados")
                    write(buffer, count)
                }
            } finally {
                inflater.end()
            }
        }
        output.fd.sync()
    }
    if (size != member.size || crc.value != member.crc) bad("tiene datos dañados")
    val head = start.toByteArray()
    if (head.size >= ELF.size && head.copyOf(ELF.size).contentEquals(ELF)) {
        if (!programs) bad("~/$path es un programa y su tipo no lo permite")
        if (!isArm64Program(head)) bad("~/$path no es un programa para arm64")
    }
    return Payload(path, digest.digest().joinToString("") { "%02x".format(it) }, size, staged)
}

/** De 64 bits, little endian, ET_DYN (lo único que abre linker64) y EM_AARCH64. */
private fun isArm64Program(head: ByteArray): Boolean {
    if (head.size < ELF_HEADER || head[4] != 2.toByte() || head[5] != 1.toByte()) return false
    val fields = ByteBuffer.wrap(head).order(ByteOrder.LITTLE_ENDIAN)
    return fields.u16(16) == 3 && fields.u16(18) == 183
}

private fun bad(reason: String): Nothing = throw AurxException(Exit.ERROR, "Paquete no válido: $reason")
