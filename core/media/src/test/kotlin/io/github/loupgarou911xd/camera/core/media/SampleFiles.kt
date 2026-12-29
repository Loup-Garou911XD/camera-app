// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.core.media

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

internal fun bytes(vararg values: Int) = ByteArray(values.size) { values[it].toByte() }

internal fun ByteArray.contains(text: String) = indexOf(text.toByteArray()) >= 0

internal fun ByteArray.indexOf(part: ByteArray): Int =
    (0..size - part.size).firstOrNull { start -> part.indices.all { this[start + it] == part[it] } } ?: -1

/** Builds a JPEG that carries every kind of private data the sanitizer must remove. */
internal object SampleJpeg {
    val start = bytes(0xFF, 0xD8)
    val end = bytes(0xFF, 0xD9)
    val jfif = segment(0xE0, "JFIF\u0000".toByteArray() + bytes(1, 1, 0, 0, 1, 0, 1, 0, 0))
    val icc = segment(0xE2, "ICC_PROFILE\u0000".toByteArray() + bytes(1, 1) + ByteArray(40) { it.toByte() })
    val adobe = segment(0xEE, "Adobe".toByteArray() + bytes(0, 100, 0, 0, 0, 0, 1))

    private val privateSegments = listOf(
        segment(0xE1, "Exif\u0000\u0000".toByteArray() + tiffWithMakeAndGps()),
        segment(0xE1, "http://ns.adobe.com/xap/1.0/\u0000<x>PLANTED-XMP</x>".toByteArray()),
        segment(0xE2, "MPF\u0000PLANTED-MPF".toByteArray()),
        segment(0xED, "Photoshop 3.0\u0000PLANTED-IPTC".toByteArray()),
        segment(0xE5, "PLANTED-VENDOR".toByteArray()),
        segment(0xFE, "PLANTED-COMMENT".toByteArray()),
    )

    val tables = segment(0xDB, ByteArray(65)) +
        segment(0xC0, bytes(8, 0, 16, 0, 16, 1, 1, 0x11, 0)) +
        segment(0xC4, ByteArray(17))

    /** Two scans, with a restart marker and an escaped 0xFF inside the image data. */
    val scans = segment(0xDA, bytes(1, 1, 0, 0, 63, 0)) + bytes(1, 2, 0xFF, 0x00, 3, 0xFF, 0xD0, 4, 5) +
        segment(0xC4, ByteArray(17) { 1 }) +
        segment(0xDA, bytes(1, 1, 0, 0, 63, 0)) + bytes(6, 7, 0xFF, 0x00, 8)

    fun withPrivateData(): ByteArray = start + jfif + privateSegments.reduce(ByteArray::plus) + icc + adobe +
        tables + scans + end + "PLANTED-TRAILER".toByteArray()

    fun segment(marker: Int, payload: ByteArray): ByteArray {
        val length = payload.size + 2
        return bytes(0xFF, marker, length shr 8, length and 0xFF) + payload
    }

    private fun tiffWithMakeAndGps(): ByteArray {
        val make = "PLANTED-MAKE\u0000".toByteArray()
        val gpsAt = 8 + 2 + 2 * 12 + 4
        val makeAt = gpsAt + 2 + 12 + 4
        return ByteBuffer.allocate(makeAt + make.size).order(ByteOrder.LITTLE_ENDIAN)
            .put("II".toByteArray()).putShort(42).putInt(8)
            .putShort(2)
            .putShort(0x010F).putShort(2).putInt(make.size).putInt(makeAt)
            .putShort(0x8825.toShort()).putShort(4).putInt(1).putInt(gpsAt)
            .putInt(0)
            .putShort(1)
            .putShort(1).putShort(2).putInt(2).put("N\u0000\u0000\u0000".toByteArray())
            .putInt(0)
            .put(make)
            .array()
    }
}

/** Builds MP4 files from nested boxes. */
internal object SampleMp4 {
    const val CREATED = 0x11223344
    const val MODIFIED = 0x55667788

    fun box(type: String, payload: ByteArray, wideSize: Boolean = false): ByteArray {
        val header = if (wideSize) 16 else 8
        val buffer = ByteBuffer.allocate(header + payload.size)
        buffer.putInt(if (wideSize) 1 else header + payload.size).put(type.toByteArray())
        if (wideSize) buffer.putLong((header + payload.size).toLong())
        return buffer.put(payload).array()
    }

    /** A header box holding both dates, followed by data that must not change. */
    fun dated(type: String, version: Int): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(bytes(version, 0, 0, 7))
        for (date in listOf(CREATED, MODIFIED)) {
            if (version == 1) out.write(ByteArray(4) { 9 })
            out.write(ByteBuffer.allocate(4).putInt(date).array())
        }
        out.write("KEEP".toByteArray())
        return box(type, out.toByteArray())
    }

    fun moov(version: Int = 0) = box(
        "moov",
        dated("mvhd", version) +
            box(
                "trak",
                dated("tkhd", version) + box("mdia", dated("mdhd", version)) +
                    box("udta", "PLANTED-TRACK".toByteArray()),
            ) +
            box("udta", "PLANTED-PLACE".toByteArray()) +
            box("meta", "PLANTED-ANDROID-VERSION".toByteArray()),
    )

    val type = box("ftyp", "isom".toByteArray() + ByteArray(4))
    val media = box("mdat", "udta-meta-mvhd-frames".toByteArray())
}
