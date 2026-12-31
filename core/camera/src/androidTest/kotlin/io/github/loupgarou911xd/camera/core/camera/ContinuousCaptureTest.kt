// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.core.camera

import android.Manifest
import android.content.Context
import android.graphics.ImageFormat
import android.hardware.camera2.CaptureResult
import android.media.ImageReader
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import io.github.loupgarou911xd.camera.core.camera.camera2.Camera2Engine
import io.github.loupgarou911xd.camera.core.settings.RawChoice
import io.github.loupgarou911xd.camera.core.settings.StillFormat
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ContinuousCaptureTest {
    @get:Rule
    val permission: GrantPermissionRule = GrantPermissionRule.grant(Manifest.permission.CAMERA)

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val scope = CoroutineScope(Dispatchers.Default)
    private val previewed = AtomicInteger()
    private val readers = mutableListOf<ImageReader>()
    private lateinit var engine: Camera2Engine
    private lateinit var lens: LensCapabilities

    @Before
    fun setUp() {
        engine = Camera2Engine(context, QuirkRegistry.Default)
        scope.launch {
            engine.previewSize.collect { size ->
                if (size == null) return@collect
                val reader = ImageReader.newInstance(size.width, size.height, ImageFormat.PRIVATE, 3)
                reader.setOnImageAvailableListener({
                    it.acquireLatestImage()?.close()
                    previewed.incrementAndGet()
                }, Handler(Looper.getMainLooper()))
                readers += reader
                engine.attachPreview(PreviewTarget(reader.surface, size))
            }
        }
        val found = runBlocking { engine.lenses.first { it.isNotEmpty() } }.firstOrNull { it.manualSensor }
        assumeTrue("No lens with manual control", found != null)
        lens = found!!
    }

    @After
    fun tearDown() {
        runBlocking { engine.close() }
        engine.release()
        scope.cancel()
        readers.forEach { it.close() }
    }

    private suspend fun open(raw: RawChoice = RawChoice.OFF) {
        engine.open(SessionConfig(lens.id, CaptureMode.PRO, StillFormat.JPEG, video = null, raw = raw))
        assertEquals(EngineState.Previewing, engine.state.value)
    }

    private fun request(shutterNs: Long = 100_000_000) =
        StillRequest(0, ManualControls(ManualExposure(100, shutterNs)))

    private suspend fun assertPreviewRuns() {
        val before = previewed.get()
        withTimeout(3_000) { while (previewed.get() < before + 3) delay(50) }
    }

    @Test
    fun framesFollowEachOther() = runBlocking {
        for (raw in listOf(RawChoice.OFF, RawChoice.WITH_PHOTO)) {
            if (raw != RawChoice.OFF && lens.rawSize == null) continue
            open(raw)
            val starts = mutableListOf<Long>()
            withTimeout(20_000) {
                engine.captureContinuously(request()).take(5).collect { frame ->
                    frame.use {
                        assertTrue((it.photo as ImageData.Jpeg).bytes.isNotEmpty())
                        assertEquals(raw != RawChoice.OFF, it.raw != null)
                        starts += it.startedNs!!
                    }
                }
            }
            assertEquals(5, starts.size)
            assertEquals(starts.distinct().sorted(), starts)
        }
    }

    private suspend fun openForMerging() {
        assumeTrue("Cannot merge", lens.canMerge)
        engine.open(SessionConfig(lens.id, CaptureMode.PHOTO, StillFormat.JPEG, video = null, forMerging = true))
        assertTrue(engine.uncompressed.value)
    }

    @Test
    fun shotsForMergingAreAlike() = runBlocking {
        openForMerging()
        val seen = mutableListOf<List<Any?>>()
        val manual = ManualControls(ManualExposure(400, 40_000_000), whiteBalance = WhiteBalance.Locked)
        withTimeout(20_000) {
            engine.captureContinuously(StillRequest(0, manual, plain = true)).take(8).collect { frame ->
                frame.use {
                    val picture = (it.photo as ImageData.Yuv).image
                    val result = it.result!!
                    seen += listOf(
                        picture.width,
                        result[CaptureResult.SENSOR_SENSITIVITY],
                        result[CaptureResult.SENSOR_EXPOSURE_TIME]!! / 1_000_000,
                        result[CaptureResult.COLOR_CORRECTION_GAINS],
                    )
                }
            }
        }
        assertEquals(8, seen.size)
        assertEquals("$seen", 1, seen.distinct().size)
        assertEquals(400, seen.first()[1])
        assertEquals(40L, seen.first()[2])
        withTimeout(3_000) { while (engine.openStillImages > 0) delay(20) }

        open()
        assertEquals(false, engine.uncompressed.value)
    }

    /** Automatic focus has already brought the lens there, so nothing has to be waited for. */
    @Test
    fun shotsAtTheDistanceOfThePreviewStartAtOnce() = runBlocking {
        openForMerging()
        val distance = withTimeout(5_000) { engine.readings.filterNotNull().first() }.focusDioptres
        assumeTrue(distance != null)
        delay(500)
        val manual = ManualControls(ManualExposure(400, 40_000_000), focusDioptres = distance, WhiteBalance.Locked)
        val start = SystemClock.elapsedRealtime()
        engine.captureContinuously(StillRequest(0, manual, plain = true)).first().close()
        val took = SystemClock.elapsedRealtime() - start
        assertTrue("The first shot took $took ms", took < 1_300)
    }

    /** With a curve of our own, the OnePlus 10R gives almost black pictures. */
    @Test
    fun plainShotsAreNotSharpenedAndKeepTheCurveOfTheCamera() = runBlocking {
        openForMerging()
        engine.capture(StillRequest(0, plain = true)).use { frame ->
            assertEquals(CaptureResult.EDGE_MODE_OFF, frame.result!![CaptureResult.EDGE_MODE])
            assertTrue(frame.result!![CaptureResult.TONEMAP_MODE] != CaptureResult.TONEMAP_MODE_CONTRAST_CURVE)
        }
    }

    @Test
    fun cancellingRestartsThePreview() = runBlocking {
        open()
        val frames = AtomicInteger()
        val series = launch(Dispatchers.Default) {
            engine.captureContinuously(request()).collect { frame ->
                frame.close()
                frames.incrementAndGet()
            }
        }
        withTimeout(10_000) { while (frames.get() < 2) delay(20) }
        // Changing a control must not bring the preview back in between.
        engine.update(CaptureControls(zoom = 2f))
        series.cancel()
        withTimeout(5_000) { series.join() }
        assertPreviewRuns()
        engine.capture(StillRequest(0)).use { assertTrue(it.photo != null) }
    }

    @Test
    fun slowCollectorLosesNothingAndLeaksNothing() = runBlocking {
        open(if (lens.rawSize != null) RawChoice.WITH_PHOTO else RawChoice.OFF)
        var count = 0
        withTimeout(30_000) {
            engine.captureContinuously(request(20_000_000)).take(6).onEach { delay(400) }.collect { frame ->
                frame.use { assertTrue(it.photo != null) }
                count++
            }
        }
        assertEquals(6, count)
        withTimeout(3_000) { while (engine.openStillImages > 0) delay(20) }
        assertPreviewRuns()
    }

    @Test
    fun closingEndsTheFlow() = runBlocking {
        open()
        val first = AtomicInteger()
        val series = async(Dispatchers.Default) {
            runCatching {
                engine.captureContinuously(request()).collect { frame ->
                    frame.close()
                    first.incrementAndGet()
                }
            }
        }
        withTimeout(10_000) { while (first.get() == 0) delay(20) }
        withTimeout(4_000) { engine.close() }
        val error = withTimeout(4_000) { series.await() }.exceptionOrNull()
        assertTrue("$error", error is EngineException && error.reason == null)
        assertEquals(EngineState.Closed, engine.state.value)
    }

    /** Not a check but a measurement: run by name with `-e gapSeconds 10`, and read the log. */
    @Test
    fun measureGaps() = runBlocking {
        val seconds = InstrumentationRegistry.getArguments().getString("gapSeconds")?.toLong()
        assumeTrue("Only on request", seconds != null)
        for (raw in listOf(RawChoice.OFF, RawChoice.WITH_PHOTO)) {
            if (raw != RawChoice.OFF && lens.rawSize == null) continue
            open(raw)
            val shots = mutableListOf<Pair<Long, Long>>()
            engine.captureContinuously(request(seconds!! * 1_000_000_000)).take(6).collect { frame ->
                frame.use { shots += it.startedNs!! to it.exposureNs!! }
            }
            val gaps = shots.zipWithNext { a, b -> (b.first - a.first - a.second) / 1_000_000 }
            Log.i("StarTrailGaps", "raw=$raw exposure=${shots.map { it.second / 1_000_000 }} ms, gaps=$gaps ms")
        }
    }

    @Test
    fun losingTheCameraEndsTheFlowAtOnce() = runBlocking {
        open()
        val frames = AtomicInteger()
        val series = async(Dispatchers.Default) {
            runCatching {
                engine.captureContinuously(request(lens.shutterMaxNs.coerceAtMost(3_000_000_000))).collect { frame ->
                    frame.close()
                    frames.incrementAndGet()
                }
            }
        }
        withTimeout(15_000) { while (frames.get() == 0) delay(20) }
        engine.loseCamera()
        val error = withTimeout(4_000) { series.await() }.exceptionOrNull()
        assertTrue("$error", error is EngineException)
    }

    @Test
    fun stoppingDuringTheStartBringsThePreviewBack() = runBlocking {
        open()
        // Holds the start open, because it is usually over within a few milliseconds.
        engine.beforeStep = { step -> if (step == Camera2Engine.Step.START_SERIES) Thread.sleep(100) }
        for (wait in listOf(0L, 30, 60, 150)) {
            val series = launch(Dispatchers.Default) { engine.captureContinuously(request()).collect { it.close() } }
            delay(wait)
            series.cancel()
            withTimeout(6_000) { series.join() }
            assertPreviewRuns()
        }
    }

    @Test
    fun aSeriesStartsWhileRawPicturesAreStillInUse() = runBlocking {
        assumeTrue("No RAW", lens.rawSize != null)
        open(RawChoice.WITH_PHOTO)
        val held = List(2) { engine.capture(StillRequest(0)) }
        val first = async(Dispatchers.Default) { engine.captureContinuously(request()).first().close() }
        delay(1_500)
        assertTrue("It did not wait", first.isActive)
        held.forEach { it.close() }
        withTimeout(6_000) { first.await() }
    }
}
