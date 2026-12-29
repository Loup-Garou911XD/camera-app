// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.core.media

import com.drew.imaging.jpeg.JpegMetadataReader
import com.drew.metadata.exif.ExifDirectoryBase
import com.drew.metadata.exif.GpsDirectory
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class JpegSanitizerTest {
    private val sample = SampleJpeg.withPrivateData()

    private fun exifTags(jpeg: ByteArray): Map<Int, String> =
        JpegMetadataReader.readMetadata(jpeg.inputStream()).directories
            .filter { it is ExifDirectoryBase }
            .flatMap { directory -> directory.tags.map { it.tagType to directory.getString(it.tagType) } }
            .toMap()

    @Test
    fun `sample really contains private data`() {
        assertTrue(exifTags(sample).containsValue("PLANTED-MAKE"))
        assertTrue(JpegMetadataReader.readMetadata(sample.inputStream()).containsDirectoryOfType(GpsDirectory::class.java))
    }

    @Test
    fun `removes everything private`() {
        val clean = JpegSanitizer.sanitize(sample, exifOrientation = 6)

        assertFalse(clean.contains("PLANTED"))
        assertEquals(mapOf(ExifDirectoryBase.TAG_ORIENTATION to "6"), exifTags(clean))
    }

    @Test
    fun `keeps colour data and the exact image`() {
        val clean = JpegSanitizer.sanitize(sample, exifOrientation = 1)

        for (kept in listOf(SampleJpeg.jfif, SampleJpeg.icc, SampleJpeg.adobe)) assertTrue(clean.indexOf(kept) > 0)
        val image = SampleJpeg.tables + SampleJpeg.scans + SampleJpeg.end
        assertArrayEquals(image, clean.copyOfRange(clean.size - image.size, clean.size))
    }

    @Test
    fun `writes every orientation`() {
        for (orientation in 1..8) {
            val tags = exifTags(JpegSanitizer.sanitize(sample, orientation))
            assertEquals(orientation.toString(), tags[ExifDirectoryBase.TAG_ORIENTATION])
        }
    }

    @Test
    fun `accepts padding between segments`() {
        val padded = SampleJpeg.start + bytes(0xFF, 0xFF) + SampleJpeg.jfif + SampleJpeg.tables + SampleJpeg.scans +
            SampleJpeg.end
        assertTrue(JpegSanitizer.sanitize(padded, 1).indexOf(SampleJpeg.scans) > 0)
    }

    @Test
    fun `refuses files it cannot fully understand`() {
        val body = SampleJpeg.start + SampleJpeg.tables + SampleJpeg.scans
        val broken = mapOf(
            "empty" to ByteArray(0),
            "not a jpeg" to "PNG and more".toByteArray(),
            "no end marker" to body,
            "cut inside a segment" to SampleJpeg.start + SampleJpeg.icc.copyOf(20),
            "segment longer than the file" to SampleJpeg.start + bytes(0xFF, 0xE1, 0xFF, 0xFF, 1, 2),
            "impossible segment length" to SampleJpeg.start + bytes(0xFF, 0xE1, 0, 1) + SampleJpeg.end,
            "no image" to SampleJpeg.start + SampleJpeg.jfif + SampleJpeg.end,
            "junk between segments" to SampleJpeg.start + bytes(1, 2, 3) + SampleJpeg.tables + SampleJpeg.scans +
                SampleJpeg.end,
        )
        for ((name, file) in broken) {
            assertThrows(name, SanitizeException::class.java) { JpegSanitizer.sanitize(file, 1) }
        }
    }
}
