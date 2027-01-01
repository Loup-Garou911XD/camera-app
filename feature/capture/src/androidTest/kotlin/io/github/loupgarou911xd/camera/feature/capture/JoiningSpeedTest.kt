// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.feature.capture

import android.content.Context
import android.graphics.BitmapFactory
import android.os.SystemClock
import android.util.Log
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.loupgarou911xd.camera.core.imaging.Attitude
import io.github.loupgarou911xd.camera.core.imaging.Panorama
import io.github.loupgarou911xd.camera.core.imaging.Turns
import io.github.loupgarou911xd.camera.core.imaging.YuvPicture
import io.github.loupgarou911xd.camera.core.media.AndroidImageEncoder
import io.github.loupgarou911xd.camera.core.media.PhotoJob
import io.github.loupgarou911xd.camera.core.media.PhotoSource
import io.github.loupgarou911xd.camera.core.settings.PrivacyLevel
import io.github.loupgarou911xd.camera.core.settings.StillFormat
import java.io.File
import java.nio.ByteBuffer
import java.util.Random
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread
import kotlin.math.floor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Joins the large photos of half a circle with little memory: 7, as a turn by hand has, or 12 if times are asked for.
 * Times depend on what else the computer does, so otherwise they are only written to the log:
 *
 * `ANDROID_SERIAL=emulator-5554 ./gradlew :feature:capture:connectedDebugAndroidTest --rerun`
 * `-Pandroid.testInstrumentationRunnerArguments.class=io.github.loupgarou911xd.camera.feature.capture.JoiningSpeedTest`
 * `-Pandroid.testInstrumentationRunnerArguments.joiningTimes=true`
 */
@RunWith(AndroidJUnit4::class)
class JoiningSpeedTest {
    private val turns = Turns(WIDTH / SCALE, HEIGHT / SCALE)
    private val random = Random(5)
    private val runtime = Runtime.getRuntime()

    /** The most memory that was used, rubbish included. */
    private val most = AtomicLong()

    /** Held only here. A variable of the test would hold it to the end. */
    private var panorama: Panorama? = null

    @Test
    fun largePhotosAreJoinedWithLittleMemory() {
        val isTimed = InstrumentationRegistry.getArguments().getString("joiningTimes") == "true"
        val count = if (isTimed) 12 else 7
        val step = TURN / (count - 1)
        // Running out of memory fails this test. Where an app may have more than 256 MB, the rest is taken away first.
        val taken = List((runtime.maxMemory() / MB - HEAP).toInt().coerceAtLeast(0)) { ByteArray(MB) }
        val isRunning = AtomicBoolean(true)
        val watch = thread {
            while (isRunning.get()) {
                most.set(maxOf(most.get(), used()))
                Thread.sleep(2)
            }
        }
        val times = mutableListOf<Long>()
        val refusing: Long
        val finishing: Long
        val encoded: ByteArray
        val joiningMost: Long
        val degrees: Float
        val shots: Int
        val held: Long
        val saving: Saving
        panorama = Panorama((turns.focalPixels * SCALE).toFloat(), WIDTH, HEIGHT, JoinedShots.MOST_PIXELS)
        try {
            for (i in 0 until count) {
                val real = Attitude.of(-110f + i * step, 0f, 0f)
                val shot = shot(real)
                fun off() = random.nextFloat() * 2 - 1
                val said = Attitude.of(real.yaw + off(), off(), off())
                val began = SystemClock.elapsedRealtime()
                val isJoined = runBlocking(Dispatchers.Default) { panorama!!.add(shot, said).also { panorama!!.strip(96) } }
                times += SystemClock.elapsedRealtime() - began
                assertTrue("Shot $i", isJoined)
            }
            val elsewhere = shot(Attitude.of(-170f, 0f, 0f))
            var began = SystemClock.elapsedRealtime()
            assertFalse(runBlocking(Dispatchers.Default) { panorama!!.add(elsewhere, Attitude.of(-110f + count * step, 0f, 0f)) })
            refusing = SystemClock.elapsedRealtime() - began
            began = SystemClock.elapsedRealtime()
            encoded = runBlocking { encode(StillFormat.JPEG, letsGo = false) }
            finishing = SystemClock.elapsedRealtime() - began
            joiningMost = most.get()
            degrees = panorama!!.degrees
            shots = panorama!!.shots
            held = usedWithoutRubbish()
            // The file that needs the most memory.
            saving = savePng()
        } finally {
            isRunning.set(false)
            watch.join()
        }

        val size = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(encoded, 0, encoded.size, size)
        val whole = File("/proc/self/status").readLines().first { it.startsWith("VmHWM") }.filter { it.isDigit() }.toLong() / 1024
        Log.i(
            "JoiningSpeed",
            "photos $times ms, average ${times.average().toInt()}, refusing $refusing ms, finishing $finishing ms, ${size.outWidth} by ${size.outHeight}, " +
                "heap ${joiningMost / MB - taken.size} of ${runtime.maxMemory() / MB - taken.size} MB, whole process $whole MB",
        )
        val memory = "${held / MB - taken.size} MB with the panorama, ${saving.before / MB - taken.size} MB when PNG begins, " +
            "then at most ${saving.most / MB - taken.size} MB for a file of ${saving.bytes / MB} MB"
        Log.i("JoiningSpeed", memory)
        assertEquals(count, shots)
        assertTrue("$degrees degrees", degrees > 170)
        assertEquals("Halved for lack of memory", size.outWidth to size.outHeight, saving.width to saving.height)
        assertTrue("$memory: the panorama is still held", held - saving.before > 20 * MB)
        assertTrue("${size.outWidth} by ${size.outHeight}", size.outWidth.toLong() * size.outHeight in 15_000_000..JoinedShots.MOST_PIXELS.toLong())
        if (!isTimed) return
        assertTrue("Photos took $times ms", times.average() <= 1000)
        // Without the first ones, for which the code is still cold.
        val usual = times.drop(count / 2).average()
        assertTrue("Refusing took $refusing ms, joining $usual ms", refusing <= 3 * usual)
        assertTrue("Finishing took $finishing ms", finishing <= 5000)
    }

    private fun used() = runtime.totalMemory() - runtime.freeMemory()

    /** [before] is what was in use when the file was begun, without rubbish. */
    private class Saving(val before: Long, val most: Long, val bytes: Int, val width: Int, val height: Int)

    private fun usedWithoutRubbish(): Long {
        repeat(3) {
            runtime.gc()
            Thread.sleep(100)
        }
        return used()
    }

    private fun savePng(): Saving {
        var before = 0L
        val file = runBlocking {
            encode(StillFormat.PNG, letsGo = true) {
                before = usedWithoutRubbish()
                most.set(before)
            }
        }
        val highest = most.get()
        val size = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(file, 0, file.size, size)
        return Saving(before, highest, file.size, size.outWidth, size.outHeight)
    }

    /** If it [letsGo], only the rows hold the panorama from then on, as in [JoinedShots]. */
    private suspend fun encode(format: StillFormat, letsGo: Boolean, beforeCompressing: () -> Unit = {}): ByteArray {
        val source = PhotoSource.Made(
            make = {
                val joined = panorama!!.finish()
                if (letsGo) panorama = null
                object : PhotoSource.Rows {
                    override val width = joined.width
                    override val height = joined.height

                    override fun row(y: Int, argb: IntArray) = joined.row(y, argb)
                }
            },
        )
        val job = PhotoJob(source, 0, false, null, format, 95, PrivacyLevel.PRIVATE, null)
        return AndroidImageEncoder(ApplicationProvider.getApplicationContext<Context>(), { beforeCompressing() }).encode(job).bytes
    }

    /**
     * Drawn small, because that takes far longer than joining, then enlarged.
     * Android counts direct memory as heap as well, unlike the pictures of the camera, so there is a little less for joining.
     */
    private fun shot(attitude: Attitude): YuvPicture = runBlocking {
        val small = turns.shot(attitude, darkCorners = 0.1)
        val grain = ByteArray(GRAIN) { (random.nextGaussian() * 2).toInt().toByte() }
        val luma = enlarged(small.y, small.yStride, 1, turns.width, turns.height, grain)
        val u = enlarged(small.u, small.uvStride, small.uvPixelStride, turns.width / 2, turns.height / 2, grain)
        val v = enlarged(small.v, small.uvStride, small.uvPixelStride, turns.width / 2, turns.height / 2, grain)
        YuvPicture(WIDTH, HEIGHT, luma, WIDTH, u, v, WIDTH / 2, 1)
    }

    private suspend fun enlarged(from: ByteBuffer, stride: Int, pixelStride: Int, width: Int, height: Int, grain: ByteArray): ByteBuffer {
        val into = ByteBuffer.allocateDirect(width * SCALE * height * SCALE)
        fun at(x: Int, y: Int) =
            (from.get(y.coerceIn(0, height - 1) * stride + x.coerceIn(0, width - 1) * pixelStride).toInt() and 0xFF).toFloat()
        withContext(Dispatchers.Default) {
            coroutineScope {
                (0 until height).chunked(height / PARTS + 1).map { rows ->
                    async {
                        val line = ByteArray(width * SCALE)
                        for (y in rows.first() * SCALE until (rows.last() + 1) * SCALE) {
                            val down = (y + 0.5f) / SCALE - 0.5f
                            val top = floor(down).toInt()
                            for (x in line.indices) {
                                val across = (x + 0.5f) / SCALE - 0.5f
                                val left = floor(across).toInt()
                                val fx = across - left
                                val above = at(left, top) * (1 - fx) + at(left + 1, top) * fx
                                val below = at(left, top + 1) * (1 - fx) + at(left + 1, top + 1) * fx
                                val level = above + (below - above) * (down - top) + grain[(y * 7919 + x) % GRAIN]
                                line[x] = level.toInt().coerceIn(0, 255).toByte()
                            }
                            into.duplicate().apply { position(y * line.size) }.put(line)
                        }
                    }
                }.awaitAll()
            }
        }
        return into
    }

    private companion object {
        const val WIDTH = 4000
        const val HEIGHT = 3000
        const val SCALE = 4

        /** In degrees from the first photo to the last. With a view of 60 degrees they cover 175. */
        const val TURN = 115f
        const val PARTS = 8
        const val GRAIN = 65_537
        const val MB = 1 shl 20

        /** In MB. */
        const val HEAP = 256
    }
}
