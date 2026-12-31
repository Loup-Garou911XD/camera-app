// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.core.camera

import android.Manifest
import android.content.Context
import android.graphics.BitmapFactory
import android.graphics.ImageFormat
import android.hardware.camera2.CameraAccessException
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureResult
import android.media.ImageReader
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.rule.GrantPermissionRule
import io.github.loupgarou911xd.camera.core.camera.camera2.Camera2Engine
import io.github.loupgarou911xd.camera.core.camera.camera2.CapabilityReader
import io.github.loupgarou911xd.camera.core.settings.PixelSize
import io.github.loupgarou911xd.camera.core.settings.RawChoice
import io.github.loupgarou911xd.camera.core.settings.StillFormat
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.drop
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

    @Volatile
    private var attached: PreviewTarget? = null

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
                attached = PreviewTarget(reader.surface, size).also(engine::attachPreview)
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
            assertTrue("${lens.id} optics", lens.focalLengthMm > 0 && lens.sensorWidthMm > 0 && lens.sensorHeightMm > 0)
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
            val planned = StreamPlanner.plans(lens, photoOf(lens, StillFormat.JPEG)).first().still!!

            engine.capture(StillRequest(0)).use { frame ->
                val bytes = (frame.photo as ImageData.Jpeg).bytes
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                assertEquals(planned, PixelSize(bounds.outWidth, bounds.outHeight))
                assertEquals(outputRotation(lens.sensorOrientation, 0, lens.facing), frame.rotationDegrees)
            }
        }
    }

    @Test
    fun photoIsKeptWhenReleasingFocusFails() = runBlocking {
        engine.open(photoOf(lenses().first(), StillFormat.JPEG))
        engine.beforeStep = { step ->
            if (step == Camera2Engine.Step.RELEASE_FOCUS) throw CameraAccessException(CameraAccessException.CAMERA_ERROR)
        }
        engine.capture(StillRequest(0)).use { frame ->
            assertTrue((frame.photo as ImageData.Jpeg).bytes.isNotEmpty())
        }
    }

    private fun manualLens(): LensCapabilities {
        val lens = lenses().firstOrNull { it.manualSensor }
        assumeTrue("No lens with manual control", lens != null)
        return lens!!
    }

    @Test
    fun photoUsesTheManualExposure() = runBlocking {
        val lens = manualLens()
        engine.open(photoOf(lens, StillFormat.JPEG))
        for (wanted in listOf(ManualExposure(400, 5_000_000), ManualExposure(200, 250_000_000))) {
            engine.update(CaptureControls(manual = ManualControls(wanted)))
            engine.capture(StillRequest(0)).use { frame ->
                assertEquals(wanted.iso.toFloat(), frame.result!![CaptureResult.SENSOR_SENSITIVITY]!!.toFloat(), wanted.iso * 0.05f)
                val shutter = frame.result!![CaptureResult.SENSOR_EXPOSURE_TIME]!!
                assertEquals(wanted.shutterNs.toFloat(), shutter.toFloat(), wanted.shutterNs * 0.05f)
            }
        }
    }

    @Test
    fun focusDistanceReachesThePhoto() = runBlocking {
        val lens = manualLens()
        assumeTrue("Focus is fixed", lens.closestFocusDioptres > 0)
        engine.open(photoOf(lens, StillFormat.JPEG))
        for (distance in listOf(0f, lens.closestFocusDioptres / 2)) {
            engine.update(CaptureControls(manual = ManualControls(focusDioptres = distance)))
            engine.capture(StillRequest(0)).use { frame ->
                assertEquals(distance, frame.result!![CaptureResult.LENS_FOCUS_DISTANCE]!!, lens.closestFocusDioptres * 0.05f)
            }
        }
    }

    @Test
    fun aTappedPointSurvivesARestartOfTheSameLens() = runBlocking {
        val lens = lenses().firstOrNull { it.canMeterExposure }
        assumeTrue("No metering", lens != null)
        suspend fun metered() = engine.capture(StillRequest(0)).use { frame ->
            frame.result!![CaptureResult.CONTROL_AE_REGIONS]?.map { it.rect to it.meteringWeight }
        }
        engine.open(photoOf(lens!!, StillFormat.JPEG))
        val usual = metered()
        engine.update(CaptureControls(focus = FocusPoint(0.2f, 0.3f)))
        val tapped = metered()
        assertTrue("$tapped", tapped != usual)
        engine.open(photoOf(lens, StillFormat.JPEG).copy(liveFrames = true))
        assertEquals(tapped, metered())
        delay(5_500)
        engine.open(photoOf(lens, StillFormat.JPEG))
        assertEquals("Not held for ever", usual, metered())
    }

    @Test
    fun settlingTellsWhatTheCameraUses() = runBlocking {
        engine.open(photoOf(manualLens(), StillFormat.JPEG))
        val settled = engine.settle()!!
        assertTrue("$settled", settled.iso!! > 0 && settled.shutterNs!! > 0)
        engine.capture(StillRequest(0)).close()
    }

    @Test
    fun oneRequestCanReplaceTheControls() = runBlocking {
        engine.open(photoOf(manualLens(), StillFormat.JPEG))
        val usual = ManualControls(ManualExposure(100, 10_000_000))
        engine.update(CaptureControls(manual = usual))
        val special = ManualControls(ManualExposure(800, 2_000_000))
        val isos = listOf(special, null).map { manual ->
            engine.capture(StillRequest(0, manual)).use { it.result!![CaptureResult.SENSOR_SENSITIVITY] }
        }
        assertEquals(listOf(800, 100), isos)
    }

    @Test
    fun whiteBalanceTemperatureReachesThePhoto() = runBlocking {
        val lens = manualLens()
        assumeTrue("No temperature control", lens.canSetTemperature)
        engine.open(photoOf(lens, StillFormat.JPEG))
        val gains = listOf(3_000, 8_000).map { kelvin ->
            val manual = ManualControls(whiteBalance = WhiteBalance.Temperature(kelvin))
            engine.capture(StillRequest(0, manual)).use { it.result!![CaptureResult.COLOR_CORRECTION_GAINS]!! }
        }
        assertTrue("$gains", gains[1].red / gains[1].blue > gains[0].red / gains[0].blue)
    }

    @Test
    fun readingsFollowTheCamera() = runBlocking {
        engine.open(photoOf(manualLens(), StillFormat.JPEG))
        engine.update(CaptureControls(manual = ManualControls(ManualExposure(300, 8_000_000))))
        withTimeout(3_000) { engine.readings.first { it?.iso == 300 } }
        // The preview stays quick during a long exposure.
        engine.update(CaptureControls(manual = ManualControls(ManualExposure(100, 300_000_000))))
        withTimeout(3_000) { engine.readings.first { it?.iso == 300 && it.shutterNs!! in 95_000_000L..105_000_000L } }
        engine.close()
        assertEquals(null, engine.readings.value)
    }

    /** The camera still delivers what it had begun, which must not count for the next lens. */
    @Test
    fun noReadingComesAfterClosing() = runBlocking {
        engine.open(photoOf(lenses().first(), StillFormat.JPEG))
        withTimeout(5_000) { engine.readings.first { it != null } }
        var closing: Job? = null
        // Unconfined runs on the camera thread and holds it up, so that results are waiting when closing is asked
        // for. Android passes each of them through the thread's queue twice, and closing comes in between.
        val holdingUp = launch(Dispatchers.Unconfined) {
            engine.readings.drop(1).first { it != null }
            closing = launch(Dispatchers.Default) {
                delay(200)
                engine.close()
            }
            Thread.sleep(400)
        }
        withTimeout(5_000) { holdingUp.join() }
        closing!!.join()
        delay(300)
        assertEquals(null, engine.readings.value)
    }

    @Test
    fun yuvCaptureComesWithItsOwnResult() = runBlocking {
        val lens = lenses().first()
        engine.open(photoOf(lens, StillFormat.PNG))
        val planned = StreamPlanner.plans(lens, photoOf(lens, StillFormat.PNG)).first().still!!

        repeat(3) {
            engine.capture(StillRequest(0)).use { frame ->
                val image = (frame.photo as ImageData.Yuv).image
                assertEquals(planned, PixelSize(image.width, image.height))
                assertEquals(image.timestamp, frame.result!![CaptureResult.SENSOR_TIMESTAMP])
            }
        }
    }

    private fun turnOf(lens: LensCapabilities) = config(lens.id, CaptureMode.PANORAMA)

    private fun turningLens(isUsable: (LensCapabilities) -> Boolean): LensCapabilities {
        val lens = lenses().firstOrNull { it.canTurn && isUsable(it) }
        assumeTrue("No lens for a turn", lens != null)
        return lens!!
    }

    /** Everything stays as it is during a turn, so there is nothing to wait for. */
    @Test
    fun photosOfATurnFollowEachOtherQuickly() = runBlocking {
        val lens = turningLens { it.manualSensor && it.closestFocusDioptres > 0 }
        engine.open(turnOf(lens).copy(liveFrames = true))
        assertTrue(engine.uncompressed.value)
        val fixed = ManualControls(ManualExposure(400, 5_000_000), focusDioptres = 1f, WhiteBalance.Locked)
        engine.update(CaptureControls(manual = fixed))
        withTimeout(3_000) { engine.readings.first { it?.iso == 400 && it.focusDioptres == 1f } }

        val times = List(5) {
            val before = SystemClock.elapsedRealtime()
            engine.capture(StillRequest(0)).use { frame ->
                val image = (frame.photo as ImageData.Yuv).image
                assertEquals(lens.turnSize, PixelSize(image.width, image.height))
                val result = frame.result!!
                assertEquals(CaptureResult.CONTROL_AF_MODE_OFF, result[CaptureResult.CONTROL_AF_MODE])
                assertEquals(1f, result[CaptureResult.LENS_FOCUS_DISTANCE]!!, 0.05f)
                assertEquals(400, result[CaptureResult.SENSOR_SENSITIVITY])
                assertEquals(5_000_000f, result[CaptureResult.SENSOR_EXPOSURE_TIME]!!.toFloat(), 250_000f)
                assertEquals(true, result[CaptureResult.CONTROL_AWB_LOCK])
            }
            SystemClock.elapsedRealtime() - before
        }
        Log.i("TurnTiming", "${lens.turnSize}: $times ms, together ${times.sum()} ms")
        // Giving up on the lens would take 1.5 s.
        assertTrue("The first photo waited: $times", times.first() < 1_500)
        assertTrue("$times", times.sum() < 5_000)

        val before = frames.get()
        withTimeout(5_000) { while (frames.get() < before + 5) delay(20) }
    }

    @Test
    fun afterATurnPhotosAreAutomaticAgain() = runBlocking {
        val lens = turningLens { it.manualSensor }
        engine.open(turnOf(lens))
        val fixed = ManualControls(ManualExposure(400, 5_000_000), focusDioptres = 1f, WhiteBalance.Locked, lock = true)
        engine.update(CaptureControls(manual = fixed))
        engine.capture(StillRequest(0)).close()

        engine.update(CaptureControls(manual = ManualControls()))
        engine.capture(StillRequest(0)).use { frame ->
            val result = frame.result!!
            assertEquals(CaptureResult.CONTROL_AE_MODE_ON, result[CaptureResult.CONTROL_AE_MODE])
            assertEquals(false, result[CaptureResult.CONTROL_AE_LOCK])
            assertEquals(false, result[CaptureResult.CONTROL_AWB_LOCK])
            assertTrue(result[CaptureResult.CONTROL_AF_MODE] != CaptureResult.CONTROL_AF_MODE_OFF)
        }
    }

    @Test
    fun theLockHoldsPreviewAndPhotos() = runBlocking {
        val lens = turningLens { it.canLockExposure }
        engine.open(turnOf(lens))
        engine.settle()
        engine.update(CaptureControls(manual = ManualControls(lock = true)))
        val exposures = List(3) {
            engine.capture(StillRequest(0)).use { frame ->
                val result = frame.result!!
                assertEquals(true, result[CaptureResult.CONTROL_AE_LOCK])
                assertEquals(true, result[CaptureResult.CONTROL_AWB_LOCK])
                result[CaptureResult.SENSOR_SENSITIVITY] to result[CaptureResult.SENSOR_EXPOSURE_TIME]
            }
        }
        assertEquals("$exposures", 1, exposures.toSet().size)
        val preview = engine.previewResult!!
        assertEquals("Preview", true, preview[CaptureResult.CONTROL_AE_LOCK])
        assertEquals("Preview", true, preview[CaptureResult.CONTROL_AWB_LOCK])
    }

    private val focusState get() = engine.previewResult?.get(CaptureResult.CONTROL_AF_STATE)
    private val isFocusLocked get() = focusState in LOCKED

    /** Takes photos for [ms] and looks at every preview frame meanwhile. Returns the focus distances of the photos. */
    private suspend fun turnWithHeldFocus(ms: Long): List<Float?> {
        withTimeout(3_000) { while (!isFocusLocked) delay(5) }
        val lost = AtomicInteger()
        val watching = scope.launch {
            while (true) {
                if (!isFocusLocked) lost.incrementAndGet()
                delay(5)
            }
        }
        val distances = mutableListOf<Float?>()
        val end = SystemClock.elapsedRealtime() + ms
        while (SystemClock.elapsedRealtime() < end) {
            engine.capture(StillRequest(0)).use { frame ->
                val state = frame.result!![CaptureResult.CONTROL_AF_STATE]
                assertTrue("The photo has focus state $state", state in LOCKED)
                distances += frame.result!![CaptureResult.LENS_FOCUS_DISTANCE]
            }
            delay(300)
        }
        watching.cancel()
        assertEquals("Focus was let go", 0, lost.get())
        return distances
    }

    private suspend fun continuousFocusReturns() = withTimeout(5_000) {
        val continuous = setOf(
            CaptureResult.CONTROL_AF_STATE_PASSIVE_SCAN,
            CaptureResult.CONTROL_AF_STATE_PASSIVE_FOCUSED,
            CaptureResult.CONTROL_AF_STATE_PASSIVE_UNFOCUSED,
        )
        while (focusState !in continuous) delay(5)
    }

    /** As on a lens whose focus cannot be set by hand: only the lock is used. */
    @Test
    fun theLockHoldsFocusBetweenPhotos() = runBlocking {
        engine.open(turnOf(turningLens { it.canLockExposure && it.canMeterFocus }))
        val settled = engine.settle()!!
        engine.update(CaptureControls(manual = ManualControls(lock = true)))
        val distances = turnWithHeldFocus(3_000)
        assertEquals("$distances", setOf(settled.focusDioptres), distances.toSet())

        engine.update(CaptureControls())
        continuousFocusReturns()
        engine.capture(StillRequest(0)).close()
        continuousFocusReturns()
    }

    /** Without the lock, a tapped point is let go after 5 s. */
    @Test
    fun theLockHoldsATappedPoint() = runBlocking {
        engine.open(turnOf(turningLens { it.canLockExposure && it.canMeterFocus }))
        val point = FocusPoint(0.3f, 0.4f)
        engine.update(CaptureControls(focus = point))
        val settled = engine.settle()!!
        engine.update(CaptureControls(focus = point, manual = ManualControls(lock = true)))
        // The mark on the screen may go away meanwhile.
        val distances = turnWithHeldFocus(3_000) + run {
            engine.update(CaptureControls(manual = ManualControls(lock = true)))
            turnWithHeldFocus(4_000)
        }
        assertEquals("$distances", setOf(settled.focusDioptres), distances.toSet())

        engine.update(CaptureControls())
        continuousFocusReturns()
    }

    @Test
    fun aLensThatNeverReportsHeldFocusIsWaitedForOnce() = runBlocking {
        engine.changeFocusState = { if (it in LOCKED) CaptureResult.CONTROL_AF_STATE_PASSIVE_FOCUSED else it }
        engine.open(turnOf(turningLens { it.canLockExposure && it.canMeterFocus }))
        engine.settle()
        suspend fun photoMs(): Long {
            val before = SystemClock.elapsedRealtime()
            engine.capture(StillRequest(0)).close()
            return SystemClock.elapsedRealtime() - before
        }
        repeat(2) { round ->
            engine.update(CaptureControls(manual = ManualControls(lock = true)))
            val times = List(3) { photoMs() }
            assertTrue("Round $round: $times", times[0] >= 1_500 && times.drop(1).all { it < 1_000 })
            // The next lock may be on another scene, so it gets its chance again.
            engine.update(CaptureControls())
        }
    }

    /** The camera may restart, for example for a new surface. */
    @Test
    fun theLockHoldsFocusAfterARestart() = runBlocking {
        val lens = turningLens { it.canLockExposure && it.canMeterFocus }
        engine.open(turnOf(lens))
        engine.settle()
        engine.update(CaptureControls(manual = ManualControls(lock = true)))
        engine.open(turnOf(lens))
        turnWithHeldFocus(1_000)
        engine.update(CaptureControls())
        continuousFocusReturns()
    }

    /** Motion data counts from the same moment as this clock. */
    @Test
    fun aSensorClockTellsWhenAPhotoWasTaken() = runBlocking {
        val lens = turningLens { it.hasSensorClock }
        engine.open(turnOf(lens))
        val before = SystemClock.elapsedRealtimeNanos()
        val started = engine.capture(StillRequest(0)).use { it.startedNs!! }
        // The emulated camera gives the time of its next frame, which is up to 20 ms ahead.
        val latest = SystemClock.elapsedRealtimeNanos() + 40_000_000
        assertTrue("$started is not in $before..$latest", started in before..latest)
    }

    private fun rawLens(): LensCapabilities {
        val lens = lenses().firstOrNull { it.rawSize != null }
        assumeTrue("No lens with RAW", lens != null)
        return lens!!
    }

    private fun proOf(lens: LensCapabilities, format: StillFormat, raw: RawChoice, liveFrames: Boolean = false) =
        SessionConfig(lens.id, CaptureMode.PRO, format, video = null, raw = raw, liveFrames = liveFrames)

    @Test
    fun rawAndPhotoShareOneResult() = runBlocking {
        val lens = rawLens()
        for (format in listOf(StillFormat.JPEG, StillFormat.HEIC)) {
            engine.open(proOf(lens, format, RawChoice.WITH_PHOTO))
            repeat(3) {
                engine.capture(StillRequest(0)).use { frame ->
                    val raw = frame.raw!!
                    assertEquals(ImageFormat.RAW_SENSOR, raw.image.format)
                    assertEquals(lens.rawSize, PixelSize(raw.image.width, raw.image.height))
                    assertEquals(frame.result!![CaptureResult.SENSOR_TIMESTAMP], raw.image.timestamp)
                    when (val photo = frame.photo!!) {
                        is ImageData.Jpeg -> assertTrue(photo.bytes.isNotEmpty())
                        is ImageData.Yuv -> assertEquals(raw.image.timestamp, photo.image.timestamp)
                    }
                }
            }
            assertEquals(0, engine.openStillImages)
        }
    }

    @Test
    fun rawOnlyBringsNoPhoto() = runBlocking {
        engine.open(proOf(rawLens(), StillFormat.JPEG, RawChoice.ONLY))
        engine.capture(StillRequest(0)).use { frame ->
            assertEquals(null, frame.photo)
            assertTrue(frame.raw!!.image.planes[0].buffer.hasRemaining())
        }
    }

    @Test
    fun aThirdRawPictureWaitsForRoom() = runBlocking {
        engine.open(proOf(rawLens(), StillFormat.JPEG, RawChoice.ONLY))
        val held = List(2) { engine.capture(StillRequest(0)) }
        val third = async(Dispatchers.Default) { engine.capture(StillRequest(0)) }
        delay(1_500)
        assertTrue("The third picture did not wait", third.isActive)
        held.first().close()
        withTimeout(5_000) { third.await() }.close()
        held.last().close()
        assertEquals(0, engine.openStillImages)
    }

    @Test
    fun liveFramesRunNextToPhotos() = runBlocking {
        val lens = rawLens()
        val analysed = AtomicInteger()
        engine.setAnalyzer { analysed.incrementAndGet() }
        for (raw in RawChoice.entries) {
            engine.open(proOf(lens, StillFormat.JPEG, raw, liveFrames = true))
            assertTrue("$raw", engine.liveFrames.value)
            engine.capture(StillRequest(0)).close()
            val before = analysed.get()
            withTimeout(5_000) { while (analysed.get() < before + 5) delay(50) }
        }
        engine.open(photoOf(lens, StillFormat.JPEG))
        assertEquals(false, engine.liveFrames.value)
    }

    @Test
    fun refusedOutputsFallBack() = runBlocking {
        val attempts = AtomicInteger()
        engine.beforeStep = { step ->
            require(step != Camera2Engine.Step.CONFIGURE_OUTPUTS || attempts.incrementAndGet() > 2)
        }
        engine.open(proOf(rawLens(), StillFormat.HEIC, RawChoice.WITH_PHOTO, liveFrames = true))
        assertEquals(EngineState.Previewing, engine.state.value)
        assertEquals(false, engine.liveFrames.value)
        engine.capture(StillRequest(0)).use { frame ->
            assertTrue(frame.photo is ImageData.Jpeg && frame.raw != null)
        }
    }

    /** Android limits how many cameras are open at once, whichever they are. */
    @Test
    fun aRefusedCameraStartsOnceAnyCameraIsFree() = runBlocking<Unit> {
        val lens = lenses().first()
        engine.beforeStep = { step ->
            if (step == Camera2Engine.Step.OPEN_DEVICE) {
                throw CameraAccessException(CameraAccessException.MAX_CAMERAS_IN_USE)
            }
        }
        engine.open(photoOf(lens, StillFormat.JPEG))
        assertEquals(EngineState.Failed(FailureReason.IN_USE), engine.state.value)

        engine.beforeStep = {}
        engine.cameraIsFree("another")
        withTimeout(5_000) { engine.state.first { it == EngineState.Previewing } }
    }

    /** When Android's camera process dies, the camera is unknown for a moment. */
    @Test
    fun aCameraThatIsGoneStartsOnceItIsBack() = runBlocking<Unit> {
        val lens = lenses().first()
        engine.beforeStep = { step ->
            if (step == Camera2Engine.Step.OPEN_DEVICE) throw IllegalArgumentException("Unknown device")
        }
        engine.open(photoOf(lens, StillFormat.JPEG))
        assertEquals(EngineState.Failed(FailureReason.DISCONNECTED), engine.state.value)

        engine.beforeStep = {}
        engine.cameraIsFree(lens.id.cameraId)
        withTimeout(5_000) { engine.state.first { it == EngineState.Previewing } }
    }

    @Test
    fun zoomReachesThePhoto() = runBlocking {
        val lens = lenses().first()
        assumeTrue("Needs zoom", lens.zoomMax >= 2f)
        engine.open(photoOf(lens, StillFormat.JPEG))
        engine.update(CaptureControls(zoom = 2f))
        assertEquals(2f, zoomOfPhoto(lens), 0.05f)
    }

    private suspend fun zoomOfPhoto(lens: LensCapabilities): Float = engine.capture(StillRequest(0)).use { frame ->
        val result = frame.result!!
        if (lens.usesZoomRatio && Build.VERSION.SDK_INT >= 30) return result[CaptureResult.CONTROL_ZOOM_RATIO]!!
        val sensor = context.getSystemService(CameraManager::class.java)
            .getCameraCharacteristics(lens.id.cameraId)[CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE]!!
        sensor.width() / result[CaptureResult.SCALER_CROP_REGION]!!.width().toFloat()
    }

    @Test
    fun theLastScreenCannotChangeTheControlsOfTheNextOne() = runBlocking {
        val lens = lenses().first()
        assumeTrue("Needs zoom", lens.zoomMax >= 2f)
        engine.open(photoOf(lens, StillFormat.JPEG), owner = "old", controls = CaptureControls())
        engine.update(CaptureControls(zoom = 1.5f), owner = "new")
        assertEquals("It has not opened the camera yet", 1f, zoomOfPhoto(lens), 0.05f)
        engine.open(photoOf(lens, StillFormat.JPEG), owner = "new", controls = CaptureControls(zoom = 2f))
        engine.update(CaptureControls(), owner = "old")
        assertEquals(2f, zoomOfPhoto(lens), 0.05f)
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

        val luma = (frame.photo as ImageData.Yuv).image.planes[0].buffer
        var sum = 0L
        while (luma.hasRemaining()) sum += luma.get().toInt() and 0xFF
        frame.close()
        assertTrue("The photo is black", sum > 0)
    }

    @Test
    fun photoInProgressIsFinishedBeforeTheCameraChanges() = runBlocking {
        val lenses = lenses()
        val changes = listOf<suspend () -> Unit>(
            { engine.close() },
            { engine.open(photoOf(lenses.last(), StillFormat.JPEG)) },
            { engine.detachPreview(attached!!) },
        )
        for ((i, change) in changes.withIndex()) {
            engine.open(photoOf(lenses.first(), StillFormat.JPEG))
            // This test's screen brings a new surface each time, and the camera restarts once to use it.
            delay(500)
            withTimeout(5_000) { engine.state.first { it == EngineState.Previewing } }
            val photo = async(Dispatchers.Default) { runCatching { engine.capture(StillRequest(0)) } }
            delay(20)
            change()
            val result = photo.await()
            assertTrue("change $i: ${result.exceptionOrNull()}", result.isSuccess)
            result.getOrThrow().close()
        }
    }

    @Test
    fun closingOneScreenLeavesTheNextOneRunning() = runBlocking {
        val lens = lenses().first()
        engine.open(photoOf(lens, StillFormat.JPEG), owner = "old")
        val old = attached!!
        engine.open(photoOf(lens, StillFormat.JPEG), owner = "new")
        // The new screen brings its own surface, and then the old one goes away.
        val reader = ImageReader.newInstance(old.size.width, old.size.height, ImageFormat.PRIVATE, 3)
        val newFrames = AtomicInteger()
        reader.setOnImageAvailableListener({
            it.acquireLatestImage()?.close()
            newFrames.incrementAndGet()
        }, Handler(Looper.getMainLooper()))
        readers += reader
        engine.attachPreview(PreviewTarget(reader.surface, old.size))
        engine.close(owner = "old")
        engine.detachPreview(old)

        withTimeout(5_000) { while (newFrames.get() < 5) delay(20) }
        assertEquals(EngineState.Previewing, engine.state.value)
        engine.close(owner = "new")
        assertEquals(EngineState.Closed, engine.state.value)
    }

    @Test
    fun captureWithoutPreviewIsRefused() = runBlocking {
        val error = runCatching { engine.capture(StillRequest(0)) }.exceptionOrNull()
        assertTrue("$error", error is EngineException && error.reason == null)
    }

    private companion object {
        val LOCKED = setOf(CaptureResult.CONTROL_AF_STATE_FOCUSED_LOCKED, CaptureResult.CONTROL_AF_STATE_NOT_FOCUSED_LOCKED)
    }
}
