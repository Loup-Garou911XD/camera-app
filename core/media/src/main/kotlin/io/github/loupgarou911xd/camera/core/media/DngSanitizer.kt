// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.core.media

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Removes everything from a DNG file that is not needed to develop the picture. Anything not on the list is
 * dropped, and every byte that no listed tag refers to becomes zero, so unknown data cannot slip through.
 */
object DngSanitizer {
    /** Changes [file] in place, or leaves it alone and throws [SanitizeException]. */
    fun sanitize(file: ByteArray) = DngCleaning(file).run()
}

private class DngCleaning(private val file: ByteArray) {
    private class Range(val from: Int, val until: Int)

    /** A directory is a list of tags, 12 bytes each. */
    private class Directory(val at: Int, val entries: List<ByteArray>, val next: Int)

    private val buffer = ByteBuffer.wrap(file)
    private val directories = linkedMapOf<Int, Directory>()
    private val waiting = ArrayDeque<Long>()
    private val needed = mutableListOf<Range>()

    fun run() {
        readHeader()
        while (waiting.isNotEmpty()) readDirectory(waiting.removeFirst())
        val gaps = findGaps()
        // Only now is it certain that the file can be cleaned.
        for (gap in gaps) file.fill(0, gap.from, gap.until)
        for (directory in directories.values) write(directory)
    }

    private fun readHeader() {
        need(0, HEADER)
        buffer.order(
            when (file[0].toInt().toChar() to file[1].toInt().toChar()) {
                'I' to 'I' -> ByteOrder.LITTLE_ENDIAN
                'M' to 'M' -> ByteOrder.BIG_ENDIAN
                else -> throw SanitizeException("Not a TIFF file")
            },
        )
        if (short(2) != 42) throw SanitizeException("Not a TIFF file")
        waiting += int(4)
    }

    private fun readDirectory(place: Long) {
        val at = check(place, 2)
        if (at in directories) throw SanitizeException("Directories in a circle")
        val count = short(at)
        val tableEnd = at + 2 + count * ENTRY
        check(place, 2L + count * ENTRY + 4)
        val entries = (0 until count).mapNotNull { readEntry(at + 2 + it * ENTRY) }
        if (entries.isEmpty()) throw SanitizeException("Nothing known in a directory")
        readPicture(at, count)
        val next = int(tableEnd)
        if (next != 0L) waiting += next
        directories[at] = Directory(at, entries, next.toInt())
        need(at.toLong(), 2L + entries.size * ENTRY + 4)
    }

    /** The entry as it should be, or null if it must go. */
    private fun readEntry(entry: Int): ByteArray? {
        val tag = short(entry)
        val size = sizeOf(entry)
        val value = if (size <= 4) entry + 8 else check(int(entry + 8), size)
        if (tag in EMPTIED) return text(tag, "\u0000")
        if (tag == CAMERA_MODEL) return text(tag, "DNG\u0000")
        if (tag !in NEEDED) return null
        if (tag == SUB_DIRECTORIES) waiting += numbers(entry)
        val kept = file.copyOfRange(entry, entry + ENTRY)
        // A short value leaves bytes over that nobody looks at.
        if (size > 4) need(value.toLong(), size) else kept.fill(0, 8 + size.toInt(), ENTRY)
        return kept
    }

    /** DNG readers expect some tags, so these stay with a [value] that says nothing. It fits into the entry. */
    private fun text(tag: Int, value: String): ByteArray =
        ByteBuffer.allocate(ENTRY).order(buffer.order())
            .putShort(tag.toShort()).putShort(TEXT).putInt(value.length).put(value.encodeToByteArray()).array()

    private fun readPicture(at: Int, count: Int) {
        val entries = (0 until count).map { at + 2 + it * ENTRY }.associateBy { short(it) }
        // A compressed picture is a file of its own, with room for more details.
        val compression = entries[COMPRESSION]?.let { numbers(it).singleOrNull() }
        if (compression != UNCOMPRESSED) throw SanitizeException("Unknown compression")
        for ((places, sizes) in PICTURE_PARTS) {
            val from = entries[places]?.let(::numbers).orEmpty()
            val lengths = entries[sizes]?.let(::numbers).orEmpty()
            if (from.size != lengths.size) throw SanitizeException("Picture without a size")
            for ((place, length) in from zip lengths) need(place, length)
        }
    }

    private fun numbers(entry: Int): List<Long> {
        val size = sizeOf(entry)
        val at = if (size <= 4) entry + 8 else check(int(entry + 8), size)
        val count = int(entry + 4).toInt()
        return when (short(entry + 2)) {
            SHORT -> List(count) { short(at + it * 2).toLong() }
            LONG, DIRECTORY -> List(count) { int(at + it * 4) }
            else -> throw SanitizeException("Expected a number")
        }
    }

    private fun sizeOf(entry: Int): Long {
        val unit = TYPE_SIZES.getOrNull(short(entry + 2) - 1) ?: throw SanitizeException("Unknown type")
        return int(entry + 4) * unit
    }

    private fun need(from: Long, size: Long) {
        val start = check(from, size)
        needed += Range(start, start + size.toInt())
    }

    private fun check(from: Long, size: Long): Int {
        if (from + size > file.size) throw SanitizeException("Points outside the file")
        return from.toInt()
    }

    /** What lies between the needed parts. */
    private fun findGaps(): List<Range> {
        var end = 0
        val gaps = needed.sortedBy { it.from }.map { part ->
            if (part.from < end) throw SanitizeException("Parts lie on top of each other")
            Range(end, part.from).also { end = part.until }
        }
        return gaps + Range(end, file.size)
    }

    private fun write(directory: Directory) {
        buffer.position(directory.at)
        buffer.putShort(directory.entries.size.toShort())
        directory.entries.forEach(buffer::put)
        buffer.putInt(directory.next)
    }

    private fun short(at: Int) = buffer.getShort(at).toInt() and 0xFFFF

    private fun int(at: Int) = buffer.getInt(at).toLong() and 0xFFFFFFFFL

    private companion object {
        const val HEADER = 8L
        const val ENTRY = 12
        const val SHORT = 3
        const val LONG = 4
        const val DIRECTORY = 13
        const val TEXT: Short = 2
        const val COMPRESSION = 259
        const val UNCOMPRESSED = 1L
        const val SUB_DIRECTORIES = 330

        /** Bytes per value, for the types 1 to 13. */
        val TYPE_SIZES = listOf(1, 1, 2, 4, 8, 1, 1, 2, 4, 8, 4, 8, 4)

        /** Where strips and tiles are, and how long they are. */
        val PICTURE_PARTS = listOf(273 to 279, 324 to 325)

        /** The name of the camera, which colour profiles of some editors go by. The file has its own colours. */
        const val CAMERA_MODEL = 50708

        /** Maker and model. */
        val EMPTIED = setOf(271, 272)

        val NEEDED = setOf(
            254, 256, 257, COMPRESSION, 258, 262, // Kind, size and layout of the picture
            273, 274, 277, 278, 279, 282, 283, 284, 296, // Strips, orientation and resolution
            317, 322, 323, 324, 325, SUB_DIRECTORIES, 339, // Tiles, further directories and sample format
            33421, 33422, 37398, // Colour filter and the version of its format
            50706, 50707, // DNG versions
            50710, 50711, 50712, 50713, 50714, 50715, 50716, 50717, // Colour filter layout, black and white level
            50718, 50719, 50720, 50829, 50830, // Scale, crop and the parts of the sensor in use
            50721, 50722, 50723, 50724, 50725, 50726, 50727, 50728, 50729, // Colour matrices and white balance
            50730, 50731, 50732, 50733, 50734, 50738, 50739, 50780, // Exposure, noise and sharpness to start from
            50778, 50779, 50964, 50965, // Light sources and their matrices
            50937, 50938, 50939, 50940, 50981, 50982, 51110, // Tone and colour tables
            51008, 51009, 51010, 51041, // Lens corrections and the noise profile
        )
    }
}
