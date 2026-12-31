// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.core.media

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class DngSanitizerTest {
    private val orders = listOf(ByteOrder.LITTLE_ENDIAN, ByteOrder.BIG_ENDIAN)

    /** One tag. [data] is in the byte order of the file. */
    private class Tag(val id: Int, val type: Int, val count: Int, val data: ByteArray)

    /** Places directories and data one after the other and remembers where everything went. */
    private class Tiff(private val order: ByteOrder) {
        private val out = ByteArrayOutputStream()

        /** The four bytes of the header that hold the place of the first directory are filled in at the end. */
        init {
            out.write((if (order == ByteOrder.LITTLE_ENDIAN) "II" else "MM").toByteArray())
            out.write(shorts(42) + ints(0))
        }

        val size get() = out.size()

        fun shorts(vararg values: Int): ByteArray =
            ByteBuffer.allocate(values.size * 2).order(order).apply { values.forEach { putShort(it.toShort()) } }.array()

        fun ints(vararg values: Int): ByteArray =
            ByteBuffer.allocate(values.size * 4).order(order).apply { values.forEach { putInt(it) } }.array()

        fun short(id: Int, vararg values: Int) = Tag(id, 3, values.size, shorts(*values))

        fun int(id: Int, vararg values: Int) = Tag(id, 4, values.size, ints(*values))

        fun text(id: Int, value: String) = (value + "\u0000").toByteArray().let { Tag(id, 2, it.size, it) }

        fun blob(id: Int, value: String) = value.toByteArray().let { Tag(id, 7, it.size, it) }

        fun data(bytes: ByteArray): Int = size.also { out.write(bytes) }

        fun directory(tags: List<Tag>, next: Int = 0): Int {
            val values = tags.map { if (it.data.size <= 4) it.data.copyOf(4) else ints(data(it.data)) }
            val at = size
            out.write(shorts(tags.size))
            tags.zip(values) { tag, value -> out.write(shorts(tag.id, tag.type) + ints(tag.count) + value) }
            out.write(ints(next))
            return at
        }

        fun finish(first: Int): ByteArray = out.toByteArray().also { ints(first).copyInto(it, 4) }
    }

    private val pixels = ByteArray(64) { (it + 1).toByte() }

    private fun Tiff.picture(at: Int) = listOf(
        int(256, 8), int(257, 4), short(258, 16), short(259, 1), short(262, 32803), short(274, 6), short(277, 1),
        int(278, 4), int(273, at), int(279, pixels.size),
    )

    /** Everything a private file must lose, with values that can be searched for. */
    private fun Tiff.secrets(): List<Tag> {
        val exif = directory(listOf(text(36867, "PLANTED-EXIF-DATE"), blob(37500, "PLANTED-MAKERNOTE")))
        val gps = directory(listOf(text(1, "N"), text(29, "PLANTED-GPS-DATE")))
        return listOf(
            text(270, "PLANTED-DESCRIPTION"), text(305, "PLANTED-SOFTWARE"), text(306, "PLANTED-DATE"),
            text(315, "PLANTED-ARTIST"), text(271, "PLANTED-MAKER"), text(272, "PLANTED-MODEL"), text(50735, "PLANTED-SERIAL"),
            text(36867, "PLANTED-ORIGINAL"), blob(700, "PLANTED-XMP"), blob(50740, "PLANTED-VENDOR"),
            text(65000, "PLANTED-UNKNOWN"), text(50708, "PLANTED-CAMERA"), int(34665, exif), int(34853, gps),
        )
    }

    private val kept = mapOf(
        50721 to "KEPT-COLOUR-MATRIX", 51041 to "KEPT-NOISE", 51009 to "KEPT-LENS-CORRECTION",
    )

    @Test
    fun `the camera model that readers expect says nothing`() {
        for (order in listOf(ByteOrder.LITTLE_ENDIAN, ByteOrder.BIG_ENDIAN)) {
            val file = sample(order).also(DngSanitizer::sanitize)
            assertEquals("DNG\u0000", Listing(file).directories.first().getValue(50708).decodeToString())
        }
    }

    private fun sample(order: ByteOrder, more: Tiff.() -> List<Tag> = { emptyList() }): ByteArray {
        val tiff = Tiff(order)
        return with(tiff) {
            data("PLANTED-GAP".toByteArray())
            val first = data(pixels)
            val second = data(pixels.reversedArray())
            val third = data(pixels)
            val inner = directory(picture(second) + text(306, "PLANTED-INNER-DATE"))
            val last = directory(picture(third) + text(305, "PLANTED-LAST"))
            val tags = picture(first) + secrets() + int(330, inner) + kept.map { (id, value) -> blob(id, value) } + more()
            finish(directory(tags, next = last))
        }
    }

    /**
     * Reads a TIFF file without any code from the app. Returns the tags of every directory, with their
     * content as text.
     */
    private class Listing(file: ByteArray) {
        private val buffer = ByteBuffer.wrap(file).order(
            if (file[0] == 'I'.code.toByte()) ByteOrder.LITTLE_ENDIAN else ByteOrder.BIG_ENDIAN,
        )
        val directories = mutableListOf<Map<Int, ByteArray>>()

        init {
            read(buffer.getInt(4))
        }

        private fun read(at: Int) {
            val count = buffer.getShort(at).toInt()
            val tags = mutableMapOf<Int, ByteArray>()
            for (i in 0 until count) {
                val entry = at + 2 + i * 12
                val size = when (buffer.getShort(entry + 2).toInt()) {
                    3 -> 2
                    4 -> 4
                    2, 7 -> 1
                    else -> error("The sample has no such type")
                } * buffer.getInt(entry + 4)
                val from = if (size <= 4) entry + 8 else buffer.getInt(entry + 8)
                tags[buffer.getShort(entry).toInt() and 0xFFFF] = ByteArray(size) { buffer.get(from + it) }
            }
            directories += tags
            tags[330]?.let { read(ByteBuffer.wrap(it).order(buffer.order()).getInt()) }
            buffer.getInt(at + 2 + count * 12).takeIf { it != 0 }?.let(::read)
        }

        fun picture(directory: Int): ByteArray {
            val at = ByteBuffer.wrap(directories[directory].getValue(273)).order(buffer.order()).getInt()
            val size = ByteBuffer.wrap(directories[directory].getValue(279)).order(buffer.order()).getInt()
            return ByteArray(size) { buffer.get(at + it) }
        }
    }

    private fun cleaned(file: ByteArray) = file.copyOf().also(DngSanitizer::sanitize)

    @Test
    fun `the sample really has private data`() {
        for (order in orders) {
            val listing = Listing(sample(order))
            assertEquals(3, listing.directories.size)
            assertTrue(306 in listing.directories[0] && 306 in listing.directories[1] && 305 in listing.directories[2])
        }
    }

    @Test
    fun `removes everything private`() {
        for (order in orders) {
            val clean = cleaned(sample(order))
            assertEquals(sample(order).size, clean.size)
            assertFalse("$order", clean.contains("PLANTED"))
        }
    }

    @Test
    fun `only listed tags are left, and maker and model are empty`() {
        val picture = setOf(256, 257, 258, 259, 262, 273, 274, 277, 278, 279)
        for (order in orders) {
            val directories = Listing(cleaned(sample(order))).directories
            assertEquals(picture + kept.keys + setOf(271, 272, 50708, 330), directories[0].keys)
            assertEquals(listOf(picture, picture), directories.drop(1).map { it.keys })
            for (tag in listOf(271, 272)) assertArrayEquals(ByteArray(1), directories[0].getValue(tag))
        }
    }

    @Test
    fun `keeps the picture and what is needed to develop it`() {
        for (order in orders) {
            val listing = Listing(cleaned(sample(order)))
            for ((tag, value) in kept) assertEquals(value, String(listing.directories[0].getValue(tag)))
            assertArrayEquals(pixels, listing.picture(0))
            assertArrayEquals(pixels.reversedArray(), listing.picture(1))
            assertArrayEquals(pixels, listing.picture(2))
        }
    }

    @Test
    fun `clears the bytes beside a short value`() {
        val tiff = Tiff(ByteOrder.LITTLE_ENDIAN)
        val tags = tiff.picture(tiff.data(pixels)) + Tag(50778, 3, 1, bytes(21, 0, 'X'.code, 'Y'.code))
        assertFalse(cleaned(tiff.finish(tiff.directory(tags))).contains("XY"))
    }

    @Test
    fun `cleaning twice changes nothing more`() {
        val once = cleaned(sample(ByteOrder.LITTLE_ENDIAN))
        assertArrayEquals(once, cleaned(once))
    }

    private fun assertRefused(file: ByteArray) {
        val copy = file.copyOf()
        assertThrows(SanitizeException::class.java) { DngSanitizer.sanitize(copy) }
        assertArrayEquals("A refused file must stay as it was", file, copy)
    }

    @Test
    fun `refuses a cut-off file`() {
        val file = sample(ByteOrder.LITTLE_ENDIAN)
        for (size in listOf(0, 1, 7, 8, 40, file.size / 2, file.size - 1)) assertRefused(file.copyOf(size))
    }

    @Test
    fun `refuses other files`() {
        assertRefused(SampleJpeg.withPrivateData())
        assertRefused(sample(ByteOrder.LITTLE_ENDIAN).also { it[2] = 43 })
    }

    @Test
    fun `refuses directories in a circle`() {
        for (order in orders) {
            val tiff = Tiff(order)
            val at = tiff.data(pixels)
            // A directory with nothing beside it starts where the file ends.
            val self = tiff.size
            assertEquals(self, tiff.directory(tiff.picture(at), next = self))
            assertRefused(tiff.finish(self))
            assertRefused(sampleWithInner(order) { it })
        }
    }

    /** The inner directory points back to itself, or wherever [target] says. */
    private fun sampleWithInner(order: ByteOrder, target: (Int) -> Int): ByteArray {
        val tiff = Tiff(order)
        val at = tiff.data(pixels)
        val self = tiff.size
        tiff.directory(tiff.picture(at) + tiff.int(330, target(self)))
        return tiff.finish(self)
    }

    @Test
    fun `refuses places outside the file`() {
        for (order in orders) {
            for (place in listOf(1_000_000, -8, Int.MAX_VALUE)) {
                assertRefused(sampleWithInner(order) { place })
                assertRefused(sample(order).also { ByteBuffer.wrap(it).order(order).putInt(4, place) })
                val tiff = Tiff(order)
                assertRefused(tiff.finish(tiff.directory(tiff.picture(place))))
            }
            assertRefused(sample(order) { listOf(Tag(51041, 12, Int.MAX_VALUE, ints(20, 0))) })
        }
    }

    @Test
    fun `refuses what it cannot judge`() {
        for (order in orders) {
            assertRefused(sample(order) { listOf(Tag(50714, 99, 1, ByteArray(4))) })
            val tiff = Tiff(order)
            val at = tiff.data(pixels)
            // Compressed pictures can carry details of their own.
            val tags = tiff.picture(at).map { if (it.id == 259) tiff.short(259, 7) else it }
            assertRefused(tiff.finish(tiff.directory(tags)))
            // Data that is used twice could hide what the other place gives away.
            assertRefused(tiff.finish(tiff.directory(tiff.picture(at + 1), next = tiff.directory(tiff.picture(at)))))
        }
    }
}
