// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.core.camera

import android.Manifest
import android.content.Context
import android.graphics.BitmapFactory
import android.graphics.ImageFormat
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureResult
import android.media.ImageReader
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.rule.GrantPermissionRule
import io.github.loupgarou911xd.camera.core.camera.camera2.Camera2Engine
import io.github.loupgarou911xd.camera.core.camera.camera2.CapabilityReader
import io.github.loupgarou911xd.camera.core.settings.PixelSize
import io.github.loupgarou911xd.camera.core.settings.StillFormat
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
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
class Camera2EngineTest {
    @get:Rule
    val permission: GrantPermissionRule = GrantPermissionRule.grant(Manifest.permission.CAMERA)

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val scope = CoroutineScope(Dispatchers.Default)
    private val frames = AtomicInteger()
    private val readers = mutableListOf<ImageReader>()
    private lateinit var engine: Camera2Engine

    @Before
    fun setUp() {
        engine = Camera2Engine(context, QuirkRegistry.Default)
        // Plays the part of the screen: provides a surface of whatever size the engine asks for.
        scope.launch {
            engine.previewSize.collect { size ->
                if (size == null) return@collect
                val reader = ImageReader.newInstance(size.width, size.height, ImageFormat.PRIVATE, 3)
                reader.setOnImageAvailableListener({
                    it.acquireLatestImage()?.close()
                    frames.incrementAndGet()
                }, Handler(Looper.getMainLooper()))
                readers += reader
                engine.attachPreview(PreviewTarget(reader.surface, size))
            }
        }
    }

    @After
    fun tearDown() {
        runBlocking { engine.close() }
        engine.release()
        scope.cancel()
        readers.forEach { it.close() }
    }

    private fun lenses() = CapabilityReader(context.getSystemService(CameraManager::class.java)).readAll()

    private fun config(lens: LensId, mode: CaptureMode = CaptureMode.PHOTO) =
        SessionConfig(lens, mode, StillFormat.JPEG, video = null)

    @Test
    fun everyLensReportsPreviewAndJpegSizes() {
        val lenses = lenses()
        assertTrue("No cameras found", lenses.isNotEmpty())
        for (lens in lenses) {
            assertTrue("${lens.id} preview", lens.previewSizes.isNotEmpty())
            assertTrue("${lens.id} jpeg", lens.jpegSizes.isNotEmpty())
            assertTrue("${lens.id} optics", lens.focalLengthMm > 0 && lens.sensorWidthMm > 0)
        }
    }

    @Test
    fun openReachesPreviewingAndDeliversFrames() = runBlocking {
        for (lens in lenses()) {
            withTimeout(5_000) { engine.open(config(lens.id)) }
            assertEquals(EngineState.Previewing, engine.state.value)

            val before = frames.get()
            withTimeout(5_000) { while (frames.get() < before + 5) delay(20) }
        }
    }

    @Test
    fun rapidSwitchesEndOnTheLastLens() = runBlocking {
        val ids = lenses().map { it.id }
        assumeTrue("Needs two cameras", ids.size >= 2)

        repeat(20) { i ->
            scope.launch { engine.open(config(ids[i % 2])) }
            delay(50)
        }
        withTimeout(10_000) { engine.open(config(ids[1])) }

        assertEquals(EngineState.Previewing, engine.state.value)
        assertEquals(ids[1].cameraId, engine.openCameraId)
    }

    @Test
    fun closeDuringOpeningEndsClosed() = runBlocking {
        scope.launch { engine.open(config(lenses().first().id)) }
        withTimeout(5_000) { engine.state.first { it == EngineState.Opening } }

        engine.close()
        delay(1_000)

        assertEquals(EngineState.Closed, engine.state.value)
        assertEquals(null, engine.openCameraId)
    }

    @Test
    fun changingModeKeepsTheDeviceOpen() = runBlocking {
        val lens = lenses().first().id
        engine.open(config(lens))
        engine.open(config(lens, CaptureMode.SCAN))

        assertEquals(EngineState.Previewing, engine.state.value)
        assertEquals(1, engine.deviceOpenCount)
    }

    private fun photoOf(lens: LensCapabilities, format: StillFormat) =
        SessionConfig(lens.id, CaptureMode.PHOTO, format, video = null)

    @Test
    fun jpegCaptureHasThePlannedSize() = runBlocking {
        for (lens in lenses()) {
            engine.open(photoOf(lens, StillFormat.JPEG))
            val planned = StreamPlanner.plan(lens, CaptureMode.PHOTO, StillFormat.JPEG, null).still!!

            engine.capture(StillRequest(0)).use { frame ->
                val bytes = (frame.image as ImageData.Jpeg).bytes
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                assertEquals(planned, PixelSize(bounds.outWidth, bounds.outHeight))
                assertEquals(outputRotation(lens.sensorOrientation, 0, lens.facing), frame.rotationDegrees)
            }
        }
    }

    @Test
    fun yuvCaptureComesWithItsOwnResult() = runBlocking {
        val lens = lenses().first()
        engine.open(photoOf(lens, StillFormat.PNG))
        val planned = StreamPlanner.plan(lens, CaptureMode.PHOTO, StillFormat.PNG, null).still!!

        repeat(3) {
            engine.capture(StillRequest(0)).use { frame ->
                val image = (frame.image as ImageData.Yuv).image
                assertEquals(planned, PixelSize(image.width, image.height))
                assertEquals(image.timestamp, frame.result!![CaptureResult.SENSOR_TIMESTAMP])
            }
        }
    }

    @Test
    fun zoomReachesThePhoto() = runBlocking {
        val lens = lenses().first()
        assumeTrue("Needs zoom", lens.zoomMax >= 2f)
        engine.open(photoOf(lens, StillFormat.JPEG))
        engine.update(CaptureControls(zoom = 2f))

        engine.capture(StillRequest(0)).use { frame ->
            val result = frame.result!!
            if (lens.usesZoomRatio && Build.VERSION.SDK_INT >= 30) {
                assertEquals(2f, result[CaptureResult.CONTROL_ZOOM_RATIO]!!, 0.05f)
            } else {
                val sensor = context.getSystemService(CameraManager::class.java)
                    .getCameraCharacteristics(lens.id.cameraId)[CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE]!!
                assertEquals(sensor.width() / 2f, result[CaptureResult.SCALER_CROP_REGION]!!.width().toFloat(), 40f)
            }
        }
    }

    @Test
    fun manyCapturesLeaveNoImageOpen() = runBlocking {
        val lens = lenses().first()
        for (format in listOf(StillFormat.JPEG, StillFormat.PNG)) {
            engine.open(photoOf(lens, format))
            repeat(10) { engine.capture(StillRequest(0)).close() }
            assertEquals(format.name, 0, engine.openStillImages)
        }
        assertEquals(EngineState.Previewing, engine.state.value)
    }

    @Test
    fun photoStaysReadableAfterTheCameraCloses() = runBlocking {
        engine.open(photoOf(lenses().first(), StillFormat.PNG))
        val frame = engine.capture(StillRequest(0))
        engine.close()

        val luma = (frame.image as ImageData.Yuv).image.planes[0].buffer
        var sum = 0L
        while (luma.hasRemaining()) sum += luma.get().toInt() and 0xFF
        frame.close()
        assertTrue("The photo is black", sum > 0)
    }

    @Test
    fun captureWithoutPreviewIsRefused() = runBlocking {
        val error = runCatching { engine.capture(StillRequest(0)) }.exceptionOrNull()
        assertTrue("$error", error is EngineException && error.reason == null)
    }
}
