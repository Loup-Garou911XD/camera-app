// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.core.media

import java.io.ByteArrayOutputStream
import java.io.IOException

/** The file could not be cleaned with certainty, so it must not be treated as private. */
class SanitizeException(message: String) : IOException(message)

/**
 * Rebuilds a JPEG from only the parts needed to show it. Anything not on the list is dropped, so
 * unknown vendor data cannot slip through. The compressed image is copied without changes.
 */
object JpegSanitizer {
    private const val START = 0xD8
    private const val END = 0xD9
    private const val SCAN = 0xDA
    private val RESTARTS = 0xD0..0xD7
    private val ICC_HEADER = "ICC_PROFILE\u0000".toByteArray()

    fun sanitize(input: ByteArray, exifOrientation: Int): ByteArray {
        require(exifOrientation in 1..8) { "Not an EXIF orientation: $exifOrientation" }
        if (input.size < 4 || input.unsigned(0) != 0xFF || input.unsigned(1) != START) {
            throw SanitizeException("Not a JPEG")
        }
        val output = ByteArrayOutputStream(input.size)
        output.write(input, 0, 2)
        output.write(orientationSegment(exifOrientation))

        var position = 2
        var hasImage = false
        while (true) {
            if (position >= input.size || input.unsigned(position) != 0xFF) {
                throw SanitizeException("Expected a marker")
            }
            while (position < input.size && input.unsigned(position) == 0xFF) position++
            if (position >= input.size) throw SanitizeException("File ends early")
            val marker = input.unsigned(position++)

            if (marker == END) {
                if (!hasImage) throw SanitizeException("No image data")
                output.write(0xFF)
                output.write(END)
                return output.toByteArray()
            }

            if (position + 2 > input.size) throw SanitizeException("File ends early")
            val length = (input.unsigned(position) shl 8) or input.unsigned(position + 1)
            var end = position + length
            if (length < 2 || end > input.size) throw SanitizeException("Bad segment length")
            if (marker == SCAN) {
                hasImage = true
                end = endOfScan(input, end)
            }
            if (isNeeded(marker, input, position + 2, position + length)) {
                output.write(0xFF)
                output.write(marker)
                output.write(input, position, end - position)
            }
            position = end
        }
    }

    private fun isNeeded(marker: Int, input: ByteArray, from: Int, to: Int): Boolean = when (marker) {
        in 0xC0..0xCF, // Frame headers, Huffman tables and arithmetic coding
        SCAN,
        0xDB, // Quantisation tables
        0xDC, // Number of lines
        0xDD, // Restart interval
        0xE0, // JFIF
        0xEE, // Adobe colour transform
        -> true

        0xE2 -> to - from >= ICC_HEADER.size && ICC_HEADER.indices.all { input[from + it] == ICC_HEADER[it] }
        else -> false
    }

    /** Image data runs until a marker that is neither an escaped 0xFF nor a restart. */
    private fun endOfScan(input: ByteArray, from: Int): Int {
        var position = from
        while (position + 1 < input.size) {
            if (input.unsigned(position) == 0xFF) {
                val next = input.unsigned(position + 1)
                if (next != 0x00 && next !in RESTARTS) return position
                position++
            }
            position++
        }
        throw SanitizeException("Image data has no end")
    }

    /** Written by hand because EXIF libraries add tags of their own. */
    private fun orientationSegment(orientation: Int): ByteArray {
        val exif = "Exif\u0000\u0000MM\u0000*".toByteArray() + byteArrayOf(
            0, 0, 0, 8, // The tag list starts here
            0, 1, // One tag
            0x01, 0x12, // Orientation
            0, 3, // Stored as a 16-bit number
            0, 0, 0, 1,
            0, orientation.toByte(), 0, 0,
            0, 0, 0, 0, // No further lists
        )
        return byteArrayOf(0xFF.toByte(), 0xE1.toByte(), 0, (exif.size + 2).toByte()) + exif
    }

    private fun ByteArray.unsigned(index: Int) = this[index].toInt() and 0xFF
}
