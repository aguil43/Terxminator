package dev.terxminator.aurx

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.CRC32
import java.util.zip.Deflater

/** Una entrada de un ZIP escrito a mano, para poder poner lo que un empaquetador normal no pondría. */
class ZipItem(
    val name: String,
    val data: ByteArray = ByteArray(0),
    val mode: Int = 0x81a4, // archivo regular, 0644
    val dos: Int = 0,
    val method: Int = 8,
    val flags: Int = 0,
    val declaredSize: Int? = null,
    val crc: Long? = null,
    val rawName: ByteArray? = null,
)

fun zip(items: List<ZipItem>): ByteArray {
    val body = ByteArrayOutputStream()
    val directory = ByteArrayOutputStream()
    fun bytes(size: Int, fill: ByteBuffer.() -> Unit) = ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN).apply(fill).array()
    for (item in items) {
        val name = item.rawName ?: item.name.toByteArray()
        val packed = if (item.method == 8) deflate(item.data) else item.data
        val crc = item.crc ?: CRC32().apply { update(item.data) }.value
        val size = item.declaredSize ?: item.data.size
        val offset = body.size()
        body.write(
            bytes(30) {
                putInt(0x04034b50); putShort(20); putShort(item.flags.toShort()); putShort(item.method.toShort()); putInt(0)
                putInt(crc.toInt()); putInt(packed.size); putInt(size); putShort(name.size.toShort()); putShort(0)
            },
        )
        body.write(name)
        body.write(packed)
        directory.write(
            bytes(46) {
                putInt(0x02014b50); putShort(0x0314); putShort(20); putShort(item.flags.toShort())
                putShort(item.method.toShort()); putInt(0); putInt(crc.toInt()); putInt(packed.size); putInt(size)
                putShort(name.size.toShort()); putShort(0); putShort(0); putShort(0); putShort(0)
                putInt((item.mode shl 16) or item.dos); putInt(offset)
            },
        )
        directory.write(name)
    }
    val end = bytes(22) {
        putInt(0x06054b50); putShort(0); putShort(0); putShort(items.size.toShort()); putShort(items.size.toShort())
        putInt(directory.size()); putInt(body.size()); putShort(0)
    }
    return body.toByteArray() + directory.toByteArray() + end
}

private fun deflate(data: ByteArray): ByteArray {
    val deflater = Deflater(9, true)
    deflater.setInput(data)
    deflater.finish()
    val output = ByteArrayOutputStream()
    val buffer = ByteArray(65536)
    while (!deflater.finished()) output.write(buffer, 0, deflater.deflate(buffer))
    deflater.end()
    return output.toByteArray()
}
