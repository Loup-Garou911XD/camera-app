// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.core.media

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.ImageDecoder
import android.location.Location
import androidx.exifinterface.media.ExifInterface
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.loupgarou911xd.camera.core.settings.PrivacyLevel
import io.github.loupgarou911xd.camera.core.settings.StillFormat
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.lang.ref.WeakReference
import java.nio.ByteBuffer
import java.time.Instant
import java.util.Random
import kotlin.math.abs
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ImageEncoderTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val encoder = AndroidImageEncoder(context)
    private val formats = StillFormat.entries.filter { it != StillFormat.HEIC || encoder.supportsHeic }

    private val corners = listOf(Color.RED, Color.GREEN, Color.BLUE, Color.WHITE)
    private val metadata = PhotoMetadata(
        iso = 320,
        exposureNs = 8_000_000,
        aperture = 1.8f,
        focalLengthMm = 5.6f,
        takenAt = Instant.parse("2026-12-29T10:00:00Z"),
        location = Location("test").apply { latitude = 12.5; longitude = -45.25 },
    )

    /** Red, green, blue and white quarters, clockwise from the top left except that blue is bottom left. */
    private fun quarters(width: Int = 640, height: Int = 480): Bitmap =
        Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply {
            for (x in 0 until width) for (y in 0 until height) {
                setPixel(x, y, corners[(if (x < width / 2) 0 else 1) + (if (y < height / 2) 0 else 2)])
            }
        }

    /** The same picture as camera planes, with padded rows and interleaved colour like real devices. */
    private fun quartersYuv(width: Int = 640, height: Int = 480): PhotoSource.Yuv {
        val picture = quarters(width, height)
        val rowStride = width + 32
        val luma = ByteBuffer.allocateDirect(rowStride * height)
        val chroma = ByteBuffer.allocateDirect(rowStride * height / 2)
        for (y in 0 until height) for (x in 0 until width) {
            val c = picture.getPixel(x, y)
            val (r, g, b) = Triple(Color.red(c), Color.green(c), Color.blue(c))
            luma.put(y * rowStride + x, (0.299 * r + 0.587 * g + 0.114 * b).toInt().toByte())
            if (x % 2 == 0 && y % 2 == 0) {
                val at = y / 2 * rowStride + x
                chroma.put(at, (128 - 0.1687 * r - 0.3313 * g + 0.5 * b).toInt().coerceIn(0, 255).toByte())
                chroma.put(at + 1, (128 + 0.5 * r - 0.4187 * g - 0.0813 * b).toInt().coerceIn(0, 255).toByte())
            }
        }
        val v = chroma.duplicate().apply { position(1) }.slice()
        return PhotoSource.Yuv(
            width,
            height,
            YuvPlane(luma, rowStride, 1),
            YuvPlane(chroma, rowStride, 2),
            YuvPlane(v, rowStride, 2),
        )
    }

    private fun jpegSource() = PhotoSource.Jpeg(
        ByteArrayOutputStream().also { quarters().compress(Bitmap.CompressFormat.JPEG, 95, it) }.toByteArray(),
    )

    private fun encode(
        source: PhotoSource,
        format: StillFormat,
        rotation: Int = 0,
        mirrored: Boolean = false,
        privacy: PrivacyLevel = PrivacyLevel.PRIVATE,
    ): ByteArray = encoded(source, format, rotation, mirrored, privacy).bytes

    private fun encoded(
        source: PhotoSource,
        format: StillFormat,
        rotation: Int = 0,
        mirrored: Boolean = false,
        privacy: PrivacyLevel = PrivacyLevel.PRIVATE,
    ): EncodedPhoto = runBlocking {
        encoder.encode(
            PhotoJob(
                source, rotation, mirrored, metadata.takeIf { privacy == PrivacyLevel.STANDARD }, format,
                quality = 95, privacy = privacy, folderUri = null,
            ),
        )
    }

    /** Decodes the way a gallery does, so the orientation tag is applied. */
    private fun cornersOf(file: ByteArray): List<Int> {
        val picture = ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(file))) { decoder, _, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        }
        val (w, h) = picture.width to picture.height
        return listOf(w / 4 to h / 4, w * 3 / 4 to h / 4, w / 4 to h * 3 / 4, w * 3 / 4 to h * 3 / 4)
            .map { (x, y) -> picture.getPixel(x, y) }
    }

    private fun assertCorners(message: String, expected: List<Int>, file: ByteArray) {
        val actual = cornersOf(file)
        val close = expected.zip(actual).all { (a, b) ->
            abs(Color.red(a) - Color.red(b)) < 40 && abs(Color.green(a) - Color.green(b)) < 40 &&
                abs(Color.blue(a) - Color.blue(b)) < 40
        }
        assertTrue("$message: ${actual.map(Integer::toHexString)}", close)
    }

    private val turned = mapOf(
        0 to listOf(0, 1, 2, 3),
        90 to listOf(2, 0, 3, 1),
        180 to listOf(3, 2, 1, 0),
        270 to listOf(1, 3, 0, 2),
    ).mapValues { (_, order) -> order.map { corners[it] } }

    @Test
    fun everyFormatIsUprightFromEverySource() {
        for (format in formats) for ((rotation, expected) in turned) for (mirrored in listOf(false, true)) {
            val result = if (mirrored) listOf(expected[1], expected[0], expected[3], expected[2]) else expected
            for (source in listOf(quartersYuv(), jpegSource())) {
                val name = "$format $rotation mirrored=$mirrored ${source.javaClass.simpleName}"
                assertCorners(name, result, encode(source, format, rotation, mirrored))
            }
        }
    }

    @Test
    fun finishedPicturesAreSavedAsTheyAre() {
        for (format in formats) assertCorners("$format", corners, encode(PhotoSource.Picture(quarters()), format))
    }

    /** [quarters] row by row. Only [room] pixels fit into the memory of this phone. */
    private class DrawnRows(private val picture: Bitmap, private val room: Int = Int.MAX_VALUE) : PhotoSource.Rows {
        override val width = picture.width
        override val height = picture.height
        var tries = 0

        override fun row(y: Int, argb: IntArray) {
            if (y == 0) synchronized(this) { tries++ }
            if (y >= height / 2 && width * height / (if (tries == 1) 1 else 4) > room) throw OutOfMemoryError("test")
            picture.getPixels(argb, 0, width, 0, y, width, 1)
        }
    }

    private fun made(rows: PhotoSource.Rows) = PhotoSource.Made(make = { rows })

    private fun assertSize(name: String, width: Int, height: Int, file: ByteArray) {
        val size = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(file, 0, file.size, size)
        assertEquals(name, width to height, size.outWidth to size.outHeight)
    }

    @Test
    fun aMadePictureIsHalvedWhenItDoesNotFitIntoMemory() {
        for (format in formats) {
            val whole = encoded(made(DrawnRows(quarters())), format)
            assertSize("$format", 640, 480, whole.bytes)
            assertCorners("$format", corners, whole.bytes)
            assertFalse("$format", whole.isReduced)
            val halved = encoded(made(DrawnRows(quarters(), room = 640 * 480 / 4)), format)
            assertSize("$format halved", 320, 240, halved.bytes)
            assertCorners("$format halved", corners, halved.bytes)
            assertTrue("$format halved", halved.isReduced)
            // Joined smaller from the start.
            assertTrue(encoded(PhotoSource.Made(make = { DrawnRows(quarters()) }, isReduced = true), format).isReduced)
        }
    }

    @Test
    fun aMadePictureIsHalvedUntilItCanBeCompressed() {
        for (format in formats) for ((smallest, rotation) in listOf(320 to 0, 160 to 0, 320 to 90)) {
            val name = "$format $smallest $rotation"
            val short = AndroidImageEncoder(context, beforeCompressing = { if (maxOf(it.width, it.height) > smallest) throw OutOfMemoryError("test") })
            val job = PhotoJob(
                made(DrawnRows(quarters())), rotation, false, null, format, quality = 95, PrivacyLevel.PRIVATE, folderUri = null,
            )
            val photo = runBlocking { short.encode(job) }
            assertTrue(name, photo.isReduced)
            val file = photo.bytes
            if (rotation == 0) assertSize(name, smallest, smallest * 3 / 4, file) else assertSize(name, smallest * 3 / 4, smallest, file)
            assertCorners(name, turned.getValue(rotation), file)
        }
        // There is an end to it, and other photos still fail at once.
        for (source in listOf(made(DrawnRows(quarters())), quartersYuv())) {
            var tries = 0
            val none = AndroidImageEncoder(context, beforeCompressing = { tries++; throw OutOfMemoryError("test") })
            val job = PhotoJob(source, 0, false, null, StillFormat.PNG, 95, PrivacyLevel.PRIVATE, null)
            assertThrows(OutOfMemoryError::class.java) { runBlocking { none.encode(job) } }
            assertEquals(if (source is PhotoSource.Made) 3 else 1, tries)
        }
    }

    /**
     * What Android does, which the encoder has to get along with: the error never arrives. JPEG and PNG say only that
     * they failed, and WebP says that all went well.
     */
    @Test
    fun androidHidesThatAStreamRanOutOfMemory() {
        val full = object : OutputStream() {
            override fun write(byte: Int) = throw OutOfMemoryError("test")
            override fun write(bytes: ByteArray, from: Int, count: Int) = throw OutOfMemoryError("test")
        }
        @Suppress("DEPRECATION")
        for (format in listOf(Bitmap.CompressFormat.JPEG, Bitmap.CompressFormat.PNG, Bitmap.CompressFormat.WEBP)) {
            val isDone = quarters().compress(format, 95, full)
            if (format != Bitmap.CompressFormat.WEBP) assertFalse("$format", isDone)
        }
    }

    @Test
    fun aMadePictureIsHalvedIfItsFileDoesNotFitIntoMemory() {
        for (format in formats - StillFormat.HEIC) for (size in listOf(320, 160)) {
            var width = 0
            val short = AndroidImageEncoder(
                context,
                beforeCompressing = { width = it.width },
                newBlock = { if (width > size) throw OutOfMemoryError("test") else ByteArray(it) },
            )
            val photo = runBlocking { short.encode(job(made(DrawnRows(quarters())), format)) }
            assertTrue("$format", photo.isReduced)
            assertSize("$format", size, size * 3 / 4, photo.bytes)
            assertCorners("$format", corners, photo.bytes)
        }
        // Other photos still fail, and they say that it was the memory.
        val none = AndroidImageEncoder(context, newBlock = { throw OutOfMemoryError("test") })
        assertThrows(OutOfMemoryError::class.java) { runBlocking { none.encode(job(quartersYuv(), StillFormat.PNG)) } }
    }

    /** Noise cannot be made smaller, so the file is long. */
    @Test
    fun aFileOfSeveralBlocksIsWhole() {
        val width = 1_000
        val height = 700
        val random = Random(7)
        val noise = IntArray(width * height) { random.nextInt() or (0xFF shl 24) }
        var blocks = 0
        val counting = AndroidImageEncoder(context, newBlock = { blocks++; ByteArray(it) })
        val source = PhotoSource.Picture(Bitmap.createBitmap(noise, width, height, Bitmap.Config.ARGB_8888))
        val file = runBlocking { counting.encode(job(source, StillFormat.PNG)) }.bytes
        assertTrue("$blocks blocks", blocks >= 4)
        val saved = BitmapFactory.decodeByteArray(file, 0, file.size)
        assertEquals(width to height, saved.width to saved.height)
        assertArrayEquals(noise, IntArray(width * height).also { saved.getPixels(it, 0, width, 0, 0, width, height) })
    }

    /** A picture that Android cannot encode for another reason is not tried again. */
    @Test
    fun aRealFailureStaysAFailure() {
        var tries = 0
        val broken = AndroidImageEncoder(context, beforeCompressing = { tries++; it.recycle() })
        assertThrows(Exception::class.java) { runBlocking { broken.encode(job(made(DrawnRows(quarters())), StillFormat.PNG)) } }
        assertEquals(1, tries)
    }

    @Test
    fun aMadePictureIsHalvedIfThereIsNoMemoryToTurnIt() {
        for ((rotation, expected) in turned) for (room in listOf(320, 160)) {
            val short = AndroidImageEncoder(context, beforeCopying = { width, height -> if (maxOf(width, height) > room) throw OutOfMemoryError("test") })
            val photo = runBlocking { short.encode(job(made(DrawnRows(quarters())), StillFormat.PNG, rotation)) }
            val longest = if (rotation == 0) 640 else room
            assertEquals("$rotation", rotation != 0, photo.isReduced)
            if (rotation % 180 == 0) assertSize("$rotation", longest, longest * 3 / 4, photo.bytes) else assertSize("$rotation", longest * 3 / 4, longest, photo.bytes)
            assertCorners("$rotation", expected, photo.bytes)
        }
    }

    @Test
    fun aMadePictureIsQuarteredIfThereIsNoMemoryForTheHalf() {
        val short = AndroidImageEncoder(
            context,
            beforeCompressing = { if (it.width > 320) throw OutOfMemoryError("test") },
            beforeCopying = { width, _ -> if (width > 160) throw OutOfMemoryError("test") },
        )
        val photo = runBlocking { short.encode(job(made(DrawnRows(quarters())), StillFormat.PNG)) }
        assertTrue(photo.isReduced)
        assertSize("Quarter", 160, 120, photo.bytes)
        assertCorners("Quarter", corners, photo.bytes)
    }

    private fun job(source: PhotoSource, format: StillFormat, rotation: Int = 0) =
        PhotoJob(source, rotation, false, null, format, quality = 95, PrivacyLevel.PRIVATE, folderUri = null)

    /** They can hold far more memory than the picture, and compressing needs a lot. */
    @Test
    fun theRowsAreLetGoBeforeThePictureIsCompressed() {
        var kept: WeakReference<PhotoSource.Rows>? = null
        var isGone = false
        // Made only here, so that nothing in this test holds them.
        val source = PhotoSource.Made(make = { DrawnRows(quarters()).also { kept = WeakReference(it) } })
        val watching = AndroidImageEncoder(
            context,
            beforeCompressing = {
                repeat(20) {
                    Runtime.getRuntime().gc()
                    if (kept!!.get() != null) Thread.sleep(50)
                }
                isGone = kept!!.get() == null
            },
        )
        runBlocking { watching.encode(PhotoJob(source, 0, false, null, StillFormat.PNG, 95, PrivacyLevel.PRIVATE, null)) }
        assertTrue(isGone)
    }

    @Test
    fun decodingGivesAnUprightPicture() = runBlocking {
        for (source in listOf(quartersYuv(), jpegSource())) {
            val picture = encoder.decode(source, rotation = 90, mirrored = false)
            val png = ByteArrayOutputStream().also { picture.compress(Bitmap.CompressFormat.PNG, 100, it) }
            assertCorners(source.javaClass.simpleName, turned.getValue(90), png.toByteArray())
        }
    }

    @Test
    fun aJpegIsKeptUnturnedWhenThereIsNoMemoryToLevelIt() = runBlocking {
        val source = jpegSource()
        val short = AndroidImageEncoder(context) { throw OutOfMemoryError("test") }
        val job = PhotoJob(
            source, rotation = 90, mirrored = false, metadata = null, StillFormat.JPEG,
            quality = 95, privacy = PrivacyLevel.PRIVATE, folderUri = null, tilt = 5f,
        )
        val saved = short.encode(job)
        assertTrue(saved.leftTilted)
        assertCorners("kept", turned.getValue(90), saved.bytes)
        assertNull(ExifInterface(saved.bytes.inputStream()).getAttribute(ExifInterface.TAG_MODEL))
        // Without the camera's own JPEG there is nothing to fall back to.
        assertThrows(OutOfMemoryError::class.java) { runBlocking { short.encode(job.copy(format = StillFormat.PNG)) } }
        Unit
    }

    @Test
    fun privateFilesHoldNoDetails() {
        for (format in formats) {
            val exif = ExifInterface(encode(quartersYuv(), format).inputStream())
            for (tag in DETAILS) assertNull("$format $tag", exif.getAttribute(tag))
            assertNull("$format location", exif.latLong)
        }
    }

    @Test
    fun standardFilesHoldDetails() {
        for (format in formats) for (source in listOf(quartersYuv(), jpegSource())) {
            val exif = ExifInterface(encode(source, format, privacy = PrivacyLevel.STANDARD).inputStream())
            assertEquals("$format iso", 320, exif.getAttributeInt(ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY, 0))
            assertEquals("$format exposure", 0.008, exif.getAttributeDouble(ExifInterface.TAG_EXPOSURE_TIME, 0.0), 1e-4)
            assertNotNull("$format time", exif.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL))
            assertEquals("$format latitude", 12.5, exif.latLong!![0], 1e-3)
        }
    }

    @Test
    fun privateJpegIsNotCompressedAgain() {
        val source = jpegSource()
        val saved = encode(source, StillFormat.JPEG, rotation = 90)

        val before = BitmapFactory.decodeByteArray(source.bytes, 0, source.bytes.size)
        val after = BitmapFactory.decodeByteArray(saved, 0, saved.size)
        assertTrue(before.sameAs(after))
    }

    private companion object {
        val DETAILS = listOf(
            ExifInterface.TAG_MAKE,
            ExifInterface.TAG_MODEL,
            ExifInterface.TAG_SOFTWARE,
            ExifInterface.TAG_DATETIME,
            ExifInterface.TAG_DATETIME_ORIGINAL,
            ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY,
            ExifInterface.TAG_EXPOSURE_TIME,
            ExifInterface.TAG_GPS_LATITUDE,
        )
    }
}
