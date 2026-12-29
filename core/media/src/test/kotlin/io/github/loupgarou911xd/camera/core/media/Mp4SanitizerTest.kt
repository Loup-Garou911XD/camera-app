// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.core.media

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class Mp4SanitizerTest {
    @get:Rule
    val folder = TemporaryFolder()

    private fun sanitize(content: ByteArray): ByteArray {
        val file = File(folder.root, "video.mp4").apply { writeBytes(content) }
        RandomAccessFile(file, "rw").use { Mp4Sanitizer.sanitize(it.channel) }
        return file.readBytes()
    }

    private fun assertClean(before: ByteArray) {
        val after = sanitize(before)
        assertEquals(before.size, after.size)
        assertFalse(after.contains("PLANTED"))
        for (date in listOf(SampleMp4.CREATED, SampleMp4.MODIFIED)) {
            assertEquals(-1, after.indexOf(ByteBuffer.allocate(4).putInt(date).array()))
        }
        assertTrue("media data changed", after.indexOf(SampleMp4.media.drop(8).toByteArray()) >= 0)
    }

    @Test
    fun `cleans a file with the index last`() = assertClean(SampleMp4.type + SampleMp4.media + SampleMp4.moov())

    @Test
    fun `cleans a file with the index first`() = assertClean(SampleMp4.type + SampleMp4.moov() + SampleMp4.media)

    @Test
    fun `cleans 64 bit dates`() = assertClean(SampleMp4.type + SampleMp4.media + SampleMp4.moov(version = 1))

    @Test
    fun `cleans a file with a 64 bit box size`() {
        val media = SampleMp4.box("mdat", SampleMp4.media.drop(8).toByteArray(), wideSize = true)
        assertClean(SampleMp4.type + media + SampleMp4.moov())
    }

    @Test
    fun `cleans private boxes outside the index`() {
        val extra = SampleMp4.box("uuid", "PLANTED-XMP".toByteArray()) +
            SampleMp4.box("meta", "PLANTED-META".toByteArray())
        assertClean(SampleMp4.type + SampleMp4.media + SampleMp4.moov() + extra)
    }

    @Test
    fun `changes only dates and private boxes`() {
        val header = SampleMp4.dated("mvhd", version = 0)
        val clean = sanitize(SampleMp4.box("moov", header + SampleMp4.box("udta", ByteArray(5) { 1 })))

        val expected = SampleMp4.box("mvhd", bytes(0, 0, 0, 7) + ByteArray(8) + "KEEP".toByteArray()) +
            SampleMp4.box("free", ByteArray(5))
        assertArrayEquals(SampleMp4.box("moov", expected), clean)
    }

    @Test
    fun `refuses broken files without changing them`() {
        val tooLong = SampleMp4.dated("mvhd", 0) + bytes(0, 0, 1, 0) + "udta".toByteArray()
        val broken = mapOf(
            "empty" to ByteArray(0),
            "no index" to SampleMp4.type + SampleMp4.media,
            "box longer than its parent" to SampleMp4.box("moov", tooLong),
            "box longer than the file" to SampleMp4.moov().dropLast(4).toByteArray(),
            "box shorter than its header" to SampleMp4.box("moov", bytes(0, 0, 0, 4) + "udta".toByteArray()),
            "header too short for dates" to SampleMp4.box("moov", SampleMp4.box("mvhd", ByteArray(6))),
            "unknown header version" to SampleMp4.box("moov", SampleMp4.dated("mvhd", 2)),
            "bytes left over" to SampleMp4.moov() + bytes(1, 2, 3),
        )
        for ((name, content) in broken) {
            assertThrows(name, SanitizeException::class.java) { sanitize(content) }
            assertArrayEquals(name, content, File(folder.root, "video.mp4").readBytes())
        }
    }
}
