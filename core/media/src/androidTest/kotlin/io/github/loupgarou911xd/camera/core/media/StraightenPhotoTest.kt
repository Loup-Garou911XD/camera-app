// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.core.media

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorSpace
import android.graphics.Paint
import androidx.exifinterface.media.ExifInterface
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.loupgarou911xd.camera.core.settings.PrivacyLevel
import io.github.loupgarou911xd.camera.core.settings.StillFormat
import java.io.ByteArrayOutputStream
import java.time.Instant
import kotlin.math.abs
import kotlin.math.atan2
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class StraightenPhotoTest {
    private val encoder = AndroidImageEncoder(ApplicationProvider.getApplicationContext<Context>())
    private val formats = StillFormat.entries.filter { it != StillFormat.HEIC || encoder.supportsHeic }

    /** White above and black below a horizon that must turn clockwise by [tilt] degrees to be level. */
    private fun tilted(tilt: Float, width: Int = 800, height: Int = 600): Bitmap =
        Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply {
            Canvas(this).run {
                drawColor(Color.WHITE)
                rotate(-tilt, width / 2f, height / 2f)
                drawRect(-2000f, height / 2f, 3000f, 3000f, Paint().apply { color = Color.BLACK; isAntiAlias = true })
            }
        }

    /** Where the picture turns from white to black in column [x]. */
    private fun horizon(picture: Bitmap, x: Int): Float =
        (0 until picture.height).sumOf { Color.red(picture.getPixel(x, it)) } / 255f

    private fun slope(picture: Bitmap): Float {
        val (left, right) = picture.width / 10 to picture.width * 9 / 10
        val drop = horizon(picture, right) - horizon(picture, left)
        return Math.toDegrees(atan2(drop, (right - left).toFloat()).toDouble()).toFloat()
    }

    private fun jpeg(picture: Bitmap) = PhotoSource.Jpeg(
        ByteArrayOutputStream().also { picture.compress(Bitmap.CompressFormat.JPEG, 98, it) }.toByteArray(),
    )

    private fun encode(
        source: PhotoSource,
        tilt: Float?,
        format: StillFormat = StillFormat.JPEG,
        rotation: Int = 0,
        privacy: PrivacyLevel = PrivacyLevel.PRIVATE,
    ): EncodedPhoto = runBlocking {
        val metadata = PhotoMetadata(320, 8_000_000, 1.8f, 5.6f, Instant.parse("2026-12-29T10:00:00Z"), location = null)
        encoder.encode(
            PhotoJob(
                source, rotation, mirrored = false, metadata.takeIf { privacy == PrivacyLevel.STANDARD }, format,
                quality = 98, privacy = privacy, folderUri = null, tilt = tilt,
            ),
        )
    }

    private fun decode(photo: EncodedPhoto) = BitmapFactory.decodeByteArray(photo.bytes, 0, photo.bytes.size)

    @Test
    fun aTiltedLineIsLevelAfterwards() {
        for (tilt in listOf(1f, -5f, 14.5f)) {
            // Makes sure that the picture itself is right.
            assertEquals(-tilt, slope(tilted(tilt)), 0.1f)
            for (format in formats) {
                val photo = encode(jpeg(tilted(tilt)), tilt, format)
                val picture = decode(photo)
                assertEquals("$format $tilt", 0f, slope(picture), 0.3f)
                assertFalse(photo.leftTilted)
                val crop = straightCrop(800, 600, tilt)
                assertEquals("$format $tilt", crop.width to crop.height, picture.width to picture.height)
            }
        }
    }

    @Test
    fun noEmptyCornersAreLeft() {
        val grey = Bitmap.createBitmap(401, 299, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.GRAY) }
        val level = straighten(grey, 7f)!!
        for (x in 0 until level.width) for (y in 0 until level.height) {
            assertEquals("$x $y", Color.GRAY, level.getPixel(x, y))
        }
    }

    @Test
    fun theTiltCountsAfterTurningUpright() {
        val upright = tilted(6f, width = 600, height = 800)
        // As the sensor sees it: it has to be turned by 90 degrees first.
        val sideways = Bitmap.createBitmap(800, 600, Bitmap.Config.ARGB_8888)
        Canvas(sideways).run {
            rotate(-90f)
            translate(-600f, 0f)
            drawBitmap(upright, 0f, 0f, null)
        }
        val picture = decode(encode(jpeg(sideways), 6f, rotation = 90))
        assertTrue(picture.height > picture.width)
        assertEquals(0f, slope(picture), 0.3f)
    }

    @Test
    fun smallAndLargeTiltsChangeNothing() {
        val picture = tilted(0f)
        for (tilt in listOf(0f, 0.2f, -0.2f, 16f, -40f)) assertSame(picture, straighten(picture, tilt))
        assertFalse(picture.isRecycled)
    }

    @Test
    fun coloursKeepTheirMeaning() {
        val wide = Bitmap.createBitmap(80, 60, Bitmap.Config.ARGB_8888, false, ColorSpace.get(ColorSpace.Named.DISPLAY_P3))
        val level = straighten(wide, 5f)!!
        assertEquals(ColorSpace.get(ColorSpace.Named.DISPLAY_P3), level.colorSpace)
        assertFalse(level.hasAlpha())
    }

    @Test
    fun withoutMemoryThePictureIsKept() {
        val picture = tilted(5f)
        assertNull(straighten(picture, 5f) { _, _ -> throw OutOfMemoryError() })
        assertFalse(picture.isRecycled)
        assertTrue(abs(slope(picture)) > 4f)
    }

    @Test
    fun detailsStayAsTheyWere() {
        for (format in formats) {
            val private = ExifInterface(encode(jpeg(tilted(5f)), 5f, format).bytes.inputStream())
            for (tag in listOf(ExifInterface.TAG_MAKE, ExifInterface.TAG_DATETIME, ExifInterface.TAG_F_NUMBER)) {
                assertNull("$format $tag", private.getAttribute(tag))
            }
            val standard = encode(jpeg(tilted(5f)), 5f, format, privacy = PrivacyLevel.STANDARD)
            val details = ExifInterface(standard.bytes.inputStream())
            assertNotNull("$format", details.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL))
            assertEquals("$format", 320, details.getAttributeInt(ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY, 0))
            assertEquals("$format", 0, details.rotationDegrees)
        }
    }
}
