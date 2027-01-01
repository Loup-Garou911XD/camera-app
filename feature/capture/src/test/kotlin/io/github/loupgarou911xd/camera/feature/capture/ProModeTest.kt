// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.feature.capture

import io.github.loupgarou911xd.camera.core.camera.CameraReadings
import io.github.loupgarou911xd.camera.core.camera.CaptureMode
import io.github.loupgarou911xd.camera.core.camera.EngineState
import io.github.loupgarou911xd.camera.core.camera.Facing
import io.github.loupgarou911xd.camera.core.camera.FakeCameraEngine
import io.github.loupgarou911xd.camera.core.camera.FlashMode
import io.github.loupgarou911xd.camera.core.camera.FocusPoint
import io.github.loupgarou911xd.camera.core.camera.ManualControls
import io.github.loupgarou911xd.camera.core.camera.ManualExposure
import io.github.loupgarou911xd.camera.core.camera.testLens
import io.github.loupgarou911xd.camera.core.media.SaveResult
import io.github.loupgarou911xd.camera.core.settings.AppSettings
import io.github.loupgarou911xd.camera.core.settings.MergeChoice
import io.github.loupgarou911xd.camera.core.settings.PrivacyLevel
import io.github.loupgarou911xd.camera.core.settings.RawChoice
import io.github.loupgarou911xd.camera.core.settings.SeriesKind
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ProModeTest {
    private val back = testLens(id = "0")
    private val front = testLens(id = "1", facing = Facing.FRONT).copy(isoMax = 1_600, shutterMaxNs = 200_000_000)
    private val simple = testLens(id = "2", facing = Facing.FRONT).copy(manualSensor = false)
    private val settings = FakeSettings()
    private val saver = FakeSaver()

    @Before
    fun setUp() = Dispatchers.setMain(StandardTestDispatcher())

    @After
    fun tearDown() = Dispatchers.resetMain()

    private fun newViewModel(engine: FakeCameraEngine) = CaptureViewModel(
        engine, saver, FakeVideoSaver(), settings, FakeLocation(), { true }, FakeEncoder, FakeSeriesHost(),
    )

    private fun TestScope.started(engine: FakeCameraEngine, mode: CaptureMode = CaptureMode.PRO): CaptureViewModel {
        val viewModel = newViewModel(engine)
        backgroundScope.launch { viewModel.state.collect {} }
        viewModel.startIn(mode)
        viewModel.onStart()
        runCurrent()
        return viewModel
    }

    @Test
    fun `pro needs manual control and a free choice of mode`() = runTest {
        val viewModel = started(FakeCameraEngine(listOf(back, simple)))
        assertTrue(viewModel.state.value.canUsePro)
        assertEquals(CaptureMode.PRO, viewModel.state.value.mode)

        viewModel.onFlipCamera()
        runCurrent()
        assertFalse(viewModel.state.value.canUsePro)
        assertEquals(CaptureMode.PHOTO, viewModel.state.value.mode)

        val external = newViewModel(FakeCameraEngine(listOf(back)))
        backgroundScope.launch { external.state.collect {} }
        external.useOnly(CaptureMode.PHOTO)
        external.onStart()
        runCurrent()
        assertFalse(external.state.value.canUsePro)
    }

    @Test
    fun `raw is asked for only in pro`() = runTest {
        settings.settings.value = AppSettings(raw = RawChoice.WITH_PHOTO)
        val engine = FakeCameraEngine(listOf(back))
        val viewModel = started(engine)
        assertEquals(CaptureMode.PRO to RawChoice.WITH_PHOTO, engine.config!!.mode to engine.config!!.raw)

        viewModel.onMode(CaptureMode.PHOTO)
        runCurrent()
        assertEquals(CaptureMode.PHOTO to RawChoice.OFF, engine.config!!.mode to engine.config!!.raw)
    }

    @Test
    fun `live frames are asked for only while an aid is on in a photo mode`() = runTest {
        // HDR looks at them too, see MergeControllerTest.
        val off = AppSettings(merge = MergeChoice.OFF)
        settings.settings.value = off
        val engine = FakeCameraEngine(listOf(back))
        val viewModel = started(engine, CaptureMode.PHOTO)
        assertFalse(engine.config!!.liveFrames)
        for (on in listOf(off.copy(histogram = true), off.copy(peaking = true), off.copy(zebra = true))) {
            settings.settings.value = on
            runCurrent()
            assertTrue("$on", engine.config!!.liveFrames)
            settings.settings.value = off
            runCurrent()
            assertFalse(engine.config!!.liveFrames)
        }
        settings.settings.value = AppSettings(zebra = true)
        viewModel.onMode(CaptureMode.SCAN)
        runCurrent()
        assertFalse(engine.config!!.liveFrames)
    }

    @Test
    fun `peaking alone needs no frames on a fixed focus lens`() = runTest {
        settings.settings.value = AppSettings(peaking = true)
        val engine = FakeCameraEngine(listOf(back.copy(closestFocusDioptres = 0f)))
        started(engine)
        assertFalse(engine.config!!.liveFrames)
    }

    @Test
    fun `manual values follow the lens and work only in pro`() = runTest {
        val engine = FakeCameraEngine(listOf(back, front))
        val viewModel = started(engine)
        viewModel.context.setControls { copy(manual = ManualControls(ManualExposure(3_200, 1_000_000_000))) }
        assertEquals(ManualExposure(3_200, 1_000_000_000), engine.controls.manual.exposure)

        viewModel.onMode(CaptureMode.PHOTO)
        runCurrent()
        assertEquals(ManualControls(), engine.controls.manual)

        viewModel.onMode(CaptureMode.PRO)
        viewModel.onFlipCamera()
        runCurrent()
        assertEquals(ManualExposure(1_600, 200_000_000), engine.controls.manual.exposure)
        assertEquals(ManualExposure(1_600, 200_000_000), viewModel.state.value.controls.manual.exposure)
        assertEquals(ManualControls(), newViewModel(engine).context.camera.controls.manual)
    }

    @Test
    fun `flash choices survive between photo and pro`() = runTest {
        val viewModel = started(FakeCameraEngine(listOf(back)), CaptureMode.PHOTO)
        viewModel.onFlash(FlashMode.ON)
        viewModel.onMode(CaptureMode.PRO)
        runCurrent()
        assertEquals(FlashMode.ON, viewModel.state.value.controls.flash)
    }

    @Test
    fun `a long exposure shows how long it takes`() = runTest {
        val engine = FakeCameraEngine(listOf(back))
        engine.exposure = CompletableDeferred()
        val viewModel = started(engine)
        viewModel.context.setControls { copy(manual = ManualControls(ManualExposure(100, 4_000_000_000))) }
        viewModel.onShutter()
        runCurrent()
        assertEquals(4_000_000_000, viewModel.state.value.exposingNs)
        engine.exposure!!.complete(Unit)
        runCurrent()
        assertNull(viewModel.state.value.exposingNs)

        engine.exposure = CompletableDeferred()
        viewModel.context.setControls { copy(manual = ManualControls(ManualExposure(100, 500_000_000))) }
        viewModel.onShutter()
        runCurrent()
        assertNull(viewModel.state.value.exposingNs)
    }

    @Test
    fun `leaving during a long exposure waits ten seconds and then says so`() = runTest {
        val engine = FakeCameraEngine(listOf(back))
        engine.exposure = CompletableDeferred()
        val viewModel = started(engine)
        viewModel.context.setControls { copy(manual = ManualControls(ManualExposure(100, 30_000_000_000))) }
        viewModel.onShutter()
        runCurrent()
        viewModel.onStop()
        advanceTimeBy(9_900)
        runCurrent()
        assertEquals(EngineState.Previewing, engine.state.value)
        advanceTimeBy(200)
        runCurrent()
        assertEquals(EngineState.Closed, engine.state.value)

        engine.exposure!!.complete(Unit)
        runCurrent()
        assertEquals(CaptureMessage.PhotoGivenUp, viewModel.state.value.message)
        engine.exposure = null
        viewModel.onStart()
        runCurrent()
        viewModel.onShutter()
        runCurrent()
        assertEquals(1, saver.jobs.size)
    }

    @Test
    fun `a photo for a part of the screen has its own values and name, and waits for room`() = runTest {
        val engine = FakeCameraEngine(listOf(back))
        val viewModel = started(engine)
        saver.busy.value = true
        val manual = ManualControls(ManualExposure(200, 1_000_000))
        val taken = CompletableDeferred<Boolean>()
        launch { taken.complete(viewModel.context.shoot(manual) { "base_1" }) }
        runCurrent()
        assertEquals(0, engine.captures)
        saver.busy.value = false
        runCurrent()
        assertTrue(taken.await())
        assertEquals(manual, engine.requests.single().manual)
        assertEquals("base_1", saver.jobs.single().name)
        assertEquals("content://1", viewModel.state.value.lastShot)
    }

    @Test
    fun `a missing half and a tilted or smaller photo are reported`() = runTest {
        val viewModel = started(FakeCameraEngine(listOf(back)))
        val saved = SaveResult.Saved("content://1", usedFallbackFolder = false)
        for ((result, message) in listOf(
            saved.copy(missing = SaveResult.Part.RAW) to CaptureMessage.RawMissing,
            saved.copy(missing = SaveResult.Part.PHOTO) to CaptureMessage.PhotoMissing,
            saved.copy(leftTilted = true) to CaptureMessage.NotStraightened,
            saved.copy(isReduced = true) to CaptureMessage.SavedSmaller,
            saved.copy(isReduced = true, missing = SaveResult.Part.RAW) to CaptureMessage.RawMissing,
            saved.copy(isReduced = true, leftTilted = true, usedFallbackFolder = true) to CaptureMessage.SavedSmaller,
            saved to null,
        )) {
            saver.result = result
            viewModel.onShutter()
            runCurrent()
            assertEquals(message, viewModel.state.value.message)
            viewModel.onMessageShown()
        }
    }

    @Test
    fun `a half that the camera lost is reported`() = runTest {
        // The fake camera never delivers a RAW picture.
        settings.settings.value = AppSettings(raw = RawChoice.WITH_PHOTO)
        val viewModel = started(FakeCameraEngine(listOf(back)))
        viewModel.onShutter()
        runCurrent()
        assertEquals(CaptureMessage.RawMissing, viewModel.state.value.message)
        assertEquals("content://1", viewModel.state.value.lastShot)

        viewModel.onMessageShown()
        viewModel.onMode(CaptureMode.PHOTO)
        runCurrent()
        viewModel.onShutter()
        runCurrent()
        assertNull(viewModel.state.value.message)
    }

    @Test
    fun `a half that is safe already becomes the last shot whatever the answer`() = runTest {
        val viewModel = started(FakeCameraEngine(listOf(back)))
        val half = SaveResult.Saved("content://half", usedFallbackFolder = false)
        saver.result = SaveResult.StripFailed(saved = half) { half }
        viewModel.onShutter()
        runCurrent()
        assertEquals(listOf("content://half"), viewModel.state.value.shots)
        viewModel.onSaveAsIs()
        runCurrent()
        assertEquals(listOf("content://half"), viewModel.state.value.shots)
    }

    @Test
    fun `brightness does nothing while exposure is manual`() = runTest {
        val viewModel = started(FakeCameraEngine(listOf(back)))
        viewModel.context.setControls { copy(manual = ManualControls(ManualExposure(100, 1_000_000))) }
        viewModel.onExposure(4)
        assertEquals(0, viewModel.context.camera.controls.evIndex)
        viewModel.context.setControls { copy(manual = ManualControls()) }
        viewModel.onExposure(4)
        assertEquals(4, viewModel.context.camera.controls.evIndex)
    }

    @Test
    fun `nothing changes in the middle of a series`() = runTest {
        settings.settings.value = AppSettings(series = SeriesKind.EXPOSURE, raw = RawChoice.WITH_PHOTO)
        val engine = FakeCameraEngine(listOf(back, front))
        engine.readings.value = CameraReadings(iso = 100, shutterNs = 10_000_000, focusDioptres = 1f)
        engine.exposure = CompletableDeferred()
        val viewModel = started(engine)
        viewModel.onShutter()
        runCurrent()
        assertTrue(viewModel.state.value.series.isRunning)
        val during = viewModel.context.camera
        viewModel.onZoom(4f)
        viewModel.onFlash(FlashMode.TORCH)
        viewModel.onFocus(FocusPoint(0.2f, 0.2f))
        viewModel.onExposure(3)
        viewModel.onFlipCamera()
        viewModel.onMode(CaptureMode.PHOTO)
        runCurrent()
        assertEquals(during, viewModel.context.camera)

        engine.exposure!!.complete(Unit)
        advanceTimeBy(5_000)
        runCurrent()
        assertFalse(viewModel.state.value.series.isRunning)
        // Three photos, each at its own brightness and with a RAW file of the same name.
        assertEquals(3, saver.jobs.map { it.name }.distinct().size)
        assertEquals(3, engine.requests.map { it.manual!!.exposure }.distinct().size)
        viewModel.onZoom(4f)
        assertEquals(4f, viewModel.context.camera.controls.zoom)
    }

    @Test
    fun `a photo is named by the privacy it is saved with`() = runTest {
        settings.settings.value = AppSettings(privacy = PrivacyLevel.STANDARD)
        val viewModel = started(FakeCameraEngine(listOf(back)))
        saver.busy.value = true
        launch { viewModel.context.shoot { it.name } }
        runCurrent()
        settings.settings.value = AppSettings(privacy = PrivacyLevel.PRIVATE)
        saver.busy.value = false
        runCurrent()
        assertEquals(PrivacyLevel.PRIVATE to "PRIVATE", saver.jobs.single().let { it.privacy to it.name })
    }

    @Test
    fun `a long exposure is not cut short by another choice`() = runTest {
        val engine = FakeCameraEngine(listOf(back, front))
        engine.exposure = CompletableDeferred()
        val viewModel = started(engine)
        viewModel.context.setControls { copy(manual = ManualControls(ManualExposure(100, 30_000_000_000))) }
        viewModel.onShutter()
        runCurrent()
        viewModel.onMode(CaptureMode.VIDEO)
        viewModel.onMode(CaptureMode.PHOTO)
        viewModel.onFlipCamera()
        settings.settings.value = AppSettings(histogram = true)
        advanceTimeBy(29_000)
        runCurrent()
        assertEquals(CaptureMode.PRO, viewModel.state.value.mode)
        engine.exposure!!.complete(Unit)
        runCurrent()
        assertEquals(1, saver.jobs.size)
        assertNull(viewModel.state.value.message)
        // What was changed meanwhile applies now.
        assertTrue(engine.config!!.liveFrames)
    }

    @Test
    fun `all photos of a series are levelled alike`() = runTest {
        settings.settings.value = AppSettings(series = SeriesKind.EXPOSURE, autoLevel = true)
        val engine = FakeCameraEngine(listOf(back))
        engine.readings.value = CameraReadings(iso = 100, shutterNs = 10_000_000, focusDioptres = 1f)
        engine.exposure = CompletableDeferred()
        val viewModel = started(engine)
        viewModel.aids.onGravity(Gravity(1f, 9.7f, 0f))
        viewModel.onShutter()
        runCurrent()
        viewModel.aids.onGravity(Gravity(0.5f, 9.7f, 0f))
        engine.exposure!!.complete(Unit)
        advanceTimeBy(5_000)
        runCurrent()
        assertEquals(3, saver.jobs.size)
        assertEquals(1, saver.jobs.map { it.tilt }.distinct().size)
        assertTrue(saver.jobs.first().tilt != null)
    }

    @Test
    fun `raw is missing only if the photo was taken with it`() = runTest {
        settings.settings.value = AppSettings(raw = RawChoice.WITH_PHOTO)
        val engine = FakeCameraEngine(listOf(back))
        engine.exposure = CompletableDeferred()
        val viewModel = started(engine, CaptureMode.PHOTO)
        viewModel.onShutter()
        runCurrent()
        viewModel.onMode(CaptureMode.PRO)
        engine.exposure!!.complete(Unit)
        runCurrent()
        assertEquals(1, saver.jobs.size)
        assertNull(viewModel.state.value.message)
    }

    @Test
    fun `only the owner turns raw on`() = runTest {
        val viewModel = started(FakeCameraEngine(listOf(back)))
        val asked = mutableListOf<() -> Unit>()
        val locked = LockedActions(viewModel) { asked += it }
        locked.pro.onRaw(RawChoice.ONLY)
        locked.pro.onOpen(true)
        runCurrent()
        assertEquals(RawChoice.OFF, settings.settings.value.raw)
        assertTrue(viewModel.state.value.pro.open)
        asked.single().invoke()
        runCurrent()
        assertEquals(RawChoice.ONLY, settings.settings.value.raw)
    }
}
