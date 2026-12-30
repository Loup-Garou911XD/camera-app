// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.core.media

import java.nio.ByteBuffer
import java.nio.channels.FileChannel

/**
 * Removes dates, places and software details from an MP4 in place. Private boxes become empty
 * padding of the same size, so nothing moves and the media itself is never read or rewritten.
 */
object Mp4Sanitizer {
    private val CONTAINERS = setOf("moov", "trak", "mdia")
    private val DATED = setOf("mvhd", "tkhd", "mdhd")
    private val PRIVATE = setOf("udta", "meta", "uuid")
    private const val CHUNK = 64 * 1024

    private sealed interface Edit {
        class Zero(val from: Long, val length: Long) : Edit
        class MarkAsPadding(val typeAt: Long) : Edit
    }

    /** [output] writes to the same file, for files that cannot be opened for both on one channel. */
    fun sanitize(channel: FileChannel, output: FileChannel = channel) {
        val edits = mutableListOf<Edit>()
        val types = collect(channel, 0, channel.size(), edits)
        if ("moov" !in types) throw SanitizeException("No index")
        // Nothing is written until the whole structure has been checked.
        edits.forEach { apply(output, it) }
    }

    /** Finds the edits between [from] and [to], and returns the types of the boxes there. */
    private fun collect(channel: FileChannel, from: Long, to: Long, edits: MutableList<Edit>): Set<String> {
        val types = mutableSetOf<String>()
        var start = from
        while (start < to) {
            val header = read(channel, start, 8, to)
            val shortSize = header.getInt().toLong() and 0xFFFFFFFFL
            val type = ByteArray(4).also { header.get(it) }.toString(Charsets.ISO_8859_1)
            val content = start + if (shortSize == 1L) 16 else 8
            val size = when (shortSize) {
                0L -> if (to == channel.size()) to - start else throw SanitizeException("Open-ended inner box")
                1L -> read(channel, start + 8, 8, to).getLong()
                else -> shortSize
            }
            if (size < content - start || size > to - start) throw SanitizeException("Bad box size")
            val end = start + size

            when (type) {
                in CONTAINERS -> collect(channel, content, end, edits)
                in DATED -> edits += dates(channel, content, end)
                in PRIVATE -> {
                    edits += Edit.MarkAsPadding(start + 4)
                    edits += Edit.Zero(content, end - content)
                }
            }
            types += type
            start = end
        }
        return types
    }

    private fun dates(channel: FileChannel, content: Long, end: Long): Edit {
        // Four bytes of version and flags, then the creation and modification dates.
        val length = when (read(channel, content, 4, end).get().toInt()) {
            0 -> 8L
            1 -> 16L
            else -> throw SanitizeException("Unknown header version")
        }
        if (content + 4 + length > end) throw SanitizeException("Header too short")
        return Edit.Zero(content + 4, length)
    }

    private fun read(channel: FileChannel, at: Long, count: Int, limit: Long): ByteBuffer {
        if (at + count > limit) throw SanitizeException("File ends early")
        val buffer = ByteBuffer.allocate(count)
        while (buffer.hasRemaining()) {
            if (channel.read(buffer, at + buffer.position()) < 0) throw SanitizeException("File ends early")
        }
        buffer.flip()
        return buffer
    }

    private fun apply(channel: FileChannel, edit: Edit) = when (edit) {
        is Edit.MarkAsPadding -> write(channel, ByteBuffer.wrap("free".toByteArray()), edit.typeAt)
        is Edit.Zero -> {
            var done = 0L
            while (done < edit.length) {
                val count = minOf(CHUNK.toLong(), edit.length - done).toInt()
                write(channel, ByteBuffer.allocate(count), edit.from + done)
                done += count
            }
        }
    }

    private fun write(channel: FileChannel, buffer: ByteBuffer, at: Long) {
        while (buffer.hasRemaining()) channel.write(buffer, at + buffer.position())
    }
}
