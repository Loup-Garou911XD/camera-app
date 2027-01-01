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
 * Joins 12 large photos with little memory. Times depend on what else the computer does, so they are only written to
 * the log, unless they are asked for:
 *
 * `ANDROID_SERIAL=emulator-5554 ./gradlew :feature:capture:connectedDebugAndroidTest --rerun`
 * `-Pandroid.testInstrumentationRunnerArguments.class=io.github.loupgarou911xd.camera.feature.capture.JoiningSpeedTest`
 * `-Pandroid.testInstrumentationRunnerArguments.joiningTimes=true`
 */
@RunWith(AndroidJUnit4::class)
class JoiningSpeedTest {
    private val turns = Turns(WIDTH / SCALE, HEIGHT / SCALE)
    private val random = Random(5)

    @Test
    fun twelveLargePhotosAreJoinedWithLittleMemory() {
        val runtime = Runtime.getRuntime()
        // Running out of memory fails this test. Where an app may have more than 256 MB, the rest is taken away first.
        val taken = List((runtime.maxMemory() / MB - HEAP).toInt().coerceAtLeast(0)) { ByteArray(MB) }
        val most = AtomicLong()
        val isRunning = AtomicBoolean(true)
        val watch = thread {
            while (isRunning.get()) {
                most.set(maxOf(most.get(), runtime.totalMemory() - runtime.freeMemory()))
                Thread.sleep(2)
            }
        }
        val times = mutableListOf<Long>()
        val refusing: Long
        val finishing: Long
        val encoded: ByteArray
        val panorama = Panorama((turns.focalPixels * SCALE).toFloat(), WIDTH, HEIGHT, JoinedShots.MOST_PIXELS)
        try {
            for (i in 0 until SHOTS) {
                val real = Attitude.of(-110f + i * STEP, 0f, 0f)
                val shot = shot(real)
                fun off() = random.nextFloat() * 2 - 1
                val said = Attitude.of(real.yaw + off(), off(), off())
                val began = SystemClock.elapsedRealtime()
                val isJoined = runBlocking(Dispatchers.Default) { panorama.add(shot, said).also { panorama.strip(96) } }
                times += SystemClock.elapsedRealtime() - began
                assertTrue("Shot $i", isJoined)
            }
            val elsewhere = shot(Attitude.of(-170f, 0f, 0f))
            var began = SystemClock.elapsedRealtime()
            assertFalse(runBlocking(Dispatchers.Default) { panorama.add(elsewhere, Attitude.of(-110f + SHOTS * STEP, 0f, 0f)) })
            refusing = SystemClock.elapsedRealtime() - began
            began = SystemClock.elapsedRealtime()
            encoded = runBlocking { encode(panorama) }
            finishing = SystemClock.elapsedRealtime() - began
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
                "heap ${most.get() / MB - taken.size} of ${runtime.maxMemory() / MB - taken.size} MB, whole process $whole MB",
        )
        assertEquals(SHOTS, panorama.shots)
        assertTrue("${panorama.degrees} degrees", panorama.degrees > 170)
        assertTrue("${size.outWidth} by ${size.outHeight}", size.outWidth.toLong() * size.outHeight in 15_000_000..JoinedShots.MOST_PIXELS.toLong())
        if (InstrumentationRegistry.getArguments().getString("joiningTimes") != "true") return
        assertTrue("Photos took $times ms", times.average() <= 1000)
        // Without the first ones, for which the code is still cold.
        val usual = times.drop(SHOTS / 2).average()
        assertTrue("Refusing took $refusing ms, joining $usual ms", refusing <= 3 * usual)
        assertTrue("Finishing took $finishing ms", finishing <= 5000)
    }

    private suspend fun encode(panorama: Panorama): ByteArray {
        val source = PhotoSource.Made(
            make = {
                val joined = panorama.finish()
                object : PhotoSource.Rows {
                    override val width = joined.width
                    override val height = joined.height

                    override fun row(y: Int, argb: IntArray) = joined.row(y, argb)
                }
            },
        )
        val job = PhotoJob(source, 0, false, null, StillFormat.JPEG, 95, PrivacyLevel.PRIVATE, null)
        return AndroidImageEncoder(ApplicationProvider.getApplicationContext<Context>()).encode(job).bytes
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
        const val SHOTS = 12

        /** So that 12 photos with a view of 60 degrees cover 175. */
        const val STEP = 115f / 11
        const val PARTS = 8
        const val GRAIN = 65_537
        const val MB = 1 shl 20

        /** In MB. */
        const val HEAP = 256
    }
}
