// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.feature.capture

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageFormat
import android.media.Image
import android.media.ImageReader
import android.media.ImageWriter
import android.util.Log
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.loupgarou911xd.camera.core.camera.CapturedFrame
import io.github.loupgarou911xd.camera.core.camera.ImageData
import io.github.loupgarou911xd.camera.core.imaging.Disc
import io.github.loupgarou911xd.camera.core.imaging.Pose
import io.github.loupgarou911xd.camera.core.imaging.Room
import io.github.loupgarou911xd.camera.core.imaging.Scenes
import io.github.loupgarou911xd.camera.core.imaging.YuvPicture
import io.github.loupgarou911xd.camera.core.media.AndroidDngWriter
import io.github.loupgarou911xd.camera.core.media.AndroidImageEncoder
import io.github.loupgarou911xd.camera.core.media.CacheStorage
import io.github.loupgarou911xd.camera.core.media.FileNamer
import io.github.loupgarou911xd.camera.core.media.PhotoJob
import io.github.loupgarou911xd.camera.core.media.QueuedPhotoSaver
import io.github.loupgarou911xd.camera.core.media.SaveResult
import io.github.loupgarou911xd.camera.core.settings.PrivacyLevel
import io.github.loupgarou911xd.camera.core.settings.StillFormat
import java.io.File
import java.time.Clock
import java.util.UUID
import kotlin.math.abs
import kotlin.math.log2
import kotlin.math.pow
import kotlin.math.sqrt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Drawn dark shots on their whole way through merging and encoding into a file. */
@RunWith(AndroidJUnit4::class)
class NightPhotoTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val folder = File(context.cacheDir, "night-${UUID.randomUUID()}")
    private val scope = CoroutineScope(Dispatchers.Default)
    private val saver = QueuedPhotoSaver(
        scope, AndroidImageEncoder(context), CacheStorage(folder), FileNamer(Clock.systemDefaultZone()), AndroidDngWriter(),
    )

    /** Turns pictures into images of the kind a camera delivers. */
    private val reader = ImageReader.newInstance(scene.width, scene.height, ImageFormat.YUV_420_888, IMAGES)
    private val writer = ImageWriter.newInstance(reader.surface, 2, ImageFormat.YUV_420_888)
    private var open = 0

    @After
    fun tearDown() {
        scope.cancel()
        writer.close()
        reader.close()
        folder.deleteRecursively()
    }

    private fun frame(picture: YuvPicture): CapturedFrame {
        val image = writer.dequeueInputImage()
        val (y, u, v) = image.planes
        fill(y, picture.width, picture.height) { row, x -> picture.y.get(row * picture.yStride + x) }
        for ((plane, from) in listOf(u to picture.u, v to picture.v)) {
            fill(plane, picture.width / 2, picture.height / 2) { row, x -> from.get(row * picture.uvStride + x * picture.uvPixelStride) }
        }
        writer.queueInputImage(image)
        var received = reader.acquireNextImage()
        while (received == null) {
            Thread.sleep(5)
            received = reader.acquireNextImage()
        }
        open++
        val data = ImageData.Yuv(received) {
            received.close()
            open--
        }
        return CapturedFrame(data, null, 0, mirrored = false, result = null)
    }

    private fun fill(plane: Image.Plane, width: Int, height: Int, value: (Int, Int) -> Byte) {
        for (row in 0 until height) for (x in 0 until width) {
            plane.buffer.put(row * plane.rowStride + x * plane.pixelStride, value(row, x))
        }
    }

    private suspend fun saved(shots: List<YuvPicture>, format: StillFormat, tilt: Float?, look: Look = Look.Night(gain = 1f, mostGain = 1f), majority: Boolean = false): Bitmap {
        val stack = MergedShots().begin(majority)
        for (shot in shots) stack.add(frame(shot))
        assertEquals(shots.size, stack.shots)
        val job = PhotoJob(
            stack.picture(look), 0, mirrored = false, metadata = null, format, quality = 95, PrivacyLevel.PRIVATE, folderUri = null, tilt = tilt,
        )
        val result = saver.save(job)
        assertTrue("$format: $result", result is SaveResult.Saved)
        assertEquals("Images left open", 0, open)
        val file = folder.listFiles()!!.single()
        return BitmapFactory.decodeFile(file.path).also { file.delete() }
    }

    /** How much the brightness of two pictures differs, apart from what they have in common. */
    private fun difference(a: Bitmap, b: Bitmap): Double {
        assertEquals(b.width to b.height, a.width to a.height)
        val first = IntArray(a.width)
        val second = IntArray(a.width)
        var sum = 0.0
        for (y in 0 until a.height) {
            a.getPixels(first, 0, a.width, 0, y, a.width, 1)
            b.getPixels(second, 0, a.width, 0, y, a.width, 1)
            for (x in first.indices) (first[x].green - second[x].green).let { sum += it * it }
        }
        return sqrt(sum / (a.width * a.height))
    }

    private val Int.green get() = this shr 8 and 0xFF

    @Test
    fun everyFormatHoldsAPhotoWithLittleNoise() = runBlocking {
        for (tilt in listOf(null, 4f)) for (format in StillFormat.entries) {
            val truth = saved(listOf(clean), format, tilt)
            val single = difference(saved(listOf(noisy.first()), format, tilt), truth)
            val merged = difference(saved(noisy, format, tilt), truth)
            Log.i("NightPhoto", "$format, tilt $tilt: noise of one shot $single, merged $merged")
            assertTrue("$format, tilt $tilt: one shot is not noisy ($single)", single > 3)
            assertTrue("$format, tilt $tilt: $merged of $single", merged <= single * 0.45)
        }
    }

    /** The average light of a part of the picture, as a share of white. */
    private fun Bitmap.light(columns: IntRange, rows: IntRange) =
        rows.sumOf { y -> columns.sumOf { x -> (getPixel(x, y).green / 255.0).pow(2.2) } } / (columns.count() * rows.count())

    @Test
    fun everyFormatHoldsAnHdrPhotoWithWindowAndRoom() = runBlocking {
        val room = Room()
        val shots = List(8) { i -> room.shot(stopsDarker = 3, noise = 1.0, seed = i.toLong(), dx = i % 3 * 1.4, dy = i % 4 * -1.2) }
        val ordinary = room.shot(stopsDarker = 0, noise = 1.0)
        for (format in StillFormat.entries) {
            val usual = saved(listOf(ordinary), format, tilt = null)
            val hdr = saved(shots, format, tilt = null, Look.Hdr(stops = 3))
            // Between the bars of the window.
            val glass = room.window.filter { (it - room.window.first) % 80 in 8..76 }
            fun lost(picture: Bitmap) = room.windowRows.sumOf { y -> glass.count { x -> picture.getPixel(x, y).green >= 250 } } /
                (room.windowRows.count() * glass.size).toDouble()
            assertTrue("$format: ordinary ${lost(usual)}", lost(usual) > 0.9)
            assertTrue("$format: ${lost(hdr)}", lost(hdr) < 0.01)
            val stops = log2(hdr.light(room.wall, room.wallRows) / usual.light(room.wall, room.wallRows))
            assertTrue("$format: the wall is $stops stops brighter", abs(stops) <= 0.5)
        }
    }

    @Test
    fun whoWalksThroughVanishesIfMostShotsDecide() = runBlocking {
        val truth = saved(listOf(clean), StillFormat.JPEG, tilt = null)
        // In each of the shots that the others can be laid over.
        val shots = List(8) { i -> scene.shot(seed = i.toLong(), disc = Disc(300.0, 320.0, 30.0, strength = 0.5).takeIf { i < 3 }) }
        val left = listOf(false, true).map { majority ->
            val photo = saved(shots, StillFormat.JPEG, tilt = null, majority = majority)
            abs(log2(photo.light(290..310, 310..330) / truth.light(290..310, 310..330)))
        }
        assertTrue("$left stops", left[0] > 0.3 && left[1] < 0.1)
    }

    @Test
    fun anUnusedStackGivesItsImagesBack() = runBlocking {
        val stack = MergedShots().begin()
        for (shot in noisy.take(2)) stack.add(frame(shot))
        assertEquals(2, open)
        stack.discard()
        assertEquals(0, open)
    }

    private companion object {
        const val IMAGES = 4
        val scene = Scenes()
        val clean = scene.shot(noise = 0.0)

        /** The first three are alike, so that it does not matter which of them the others are laid over. */
        val noisy = List(8) { i ->
            val pose = if (i < 3) Pose() else Pose(i * 1.7 - 8, 5 - i * 1.3, (i - 5) * 0.2)
            scene.shot(pose, seed = i.toLong())
        }
    }
}
