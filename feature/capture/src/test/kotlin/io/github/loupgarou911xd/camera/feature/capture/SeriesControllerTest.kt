// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.feature.capture

import io.github.loupgarou911xd.camera.core.camera.CameraReadings
import io.github.loupgarou911xd.camera.core.camera.CaptureControls
import io.github.loupgarou911xd.camera.core.camera.CaptureMode
import io.github.loupgarou911xd.camera.core.camera.EngineState
import io.github.loupgarou911xd.camera.core.camera.FakeCameraEngine
import io.github.loupgarou911xd.camera.core.camera.FlashMode
import io.github.loupgarou911xd.camera.core.camera.ManualControls
import io.github.loupgarou911xd.camera.core.camera.ManualExposure
import io.github.loupgarou911xd.camera.core.camera.WhiteBalance
import io.github.loupgarou911xd.camera.core.camera.testLens
import io.github.loupgarou911xd.camera.core.settings.AppSettings
import io.github.loupgarou911xd.camera.core.settings.PrivacyLevel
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
class SeriesControllerTest {
    private val lens = testLens()
    private val engine = FakeCameraEngine(listOf(lens)).apply {
        readings.value = CameraReadings(iso = 200, shutterNs = 10_000_000, focusDioptres = 2f)
    }
    private val exposure = AppSettings(series = SeriesKind.EXPOSURE)
    private val focus = AppSettings(series = SeriesKind.FOCUS, focusShots = 3)

    @Before
    fun setUp() = Dispatchers.setMain(StandardTestDispatcher())

    @After
    fun tearDown() = Dispatchers.resetMain()

    private fun TestScope.context(settings: AppSettings = exposure) =
        FakeShotContext(backgroundScope, engine, lens, settings = FakeSettings(settings))

    @Test
    fun `the shutter starts only a series that the lens can take`() = runTest {
        val context = context()
        val series = SeriesController(context)
        assertFalse(series.takesOver(AppSettings()))
        assertTrue(series.takesOver(exposure))
        assertTrue(series.takesOver(focus))
        context.cameras.value = context.camera.copy(lens = lens.copy(closestFocusDioptres = 0f))
        assertTrue(series.takesOver(exposure))
        assertFalse(series.takesOver(focus))
        context.cameras.value = context.camera.copy(lens = lens.copy(manualSensor = false))
        assertFalse(series.takesOver(exposure))
    }

    @Test
    fun `an exposure series changes only the exposure`() = runTest {
        val context = context()
        SeriesController(context).run(exposure)
        val fixed = ManualControls(focusDioptres = 2f, whiteBalance = WhiteBalance.Locked)
        assertEquals(
            listOf(5_000_000L, 10_000_000L, 20_000_000L).map { fixed.copy(exposure = ManualExposure(200, it)) },
            context.shots.map { it.first },
        )
        assertEquals(emptyList<CaptureMessage>(), context.messages)
    }

    @Test
    fun `values set by hand are kept`() = runTest {
        val context = context()
        val manual = ManualControls(ManualExposure(100, 1_000_000_000), 5f, WhiteBalance.Temperature(4_000))
        context.setControls { copy(manual = manual) }
        SeriesController(context).run(exposure)
        assertEquals(manual, context.shots[1].first)
        assertTrue(context.shots.all { it.first!!.focusDioptres == 5f && it.first!!.whiteBalance == manual.whiteBalance })
    }

    @Test
    fun `a focus series runs between the two points and changes nothing else`() = runTest {
        val context = context(focus)
        val series = SeriesController(context)
        series.run(focus)
        assertEquals(listOf(10f, 5f, 0f), context.shots.map { it.first!!.focusDioptres })

        context.shots.clear()
        context.setControls { copy(manual = manual.copy(focusDioptres = 1f)) }
        series.onFar()
        context.setControls { copy(manual = manual.copy(focusDioptres = 4f)) }
        series.onNear()
        assertEquals(4f to 1f, series.state.value.near to series.state.value.far)
        series.run(focus)
        assertEquals(listOf(4f, 2.5f, 1f), context.shots.map { it.first!!.focusDioptres })
        val rest = context.shots.map { it.first!!.copy(focusDioptres = null) }.distinct().single()
        assertEquals(ManualControls(ManualExposure(200, 10_000_000), null, WhiteBalance.Locked), rest)
    }

    @Test
    fun `the lens moves before each photo of a focus series`() = runTest {
        val context = context(focus)
        val shown = mutableListOf<Float?>()
        context.onShoot = {
            shown += context.camera.controls.manual.focusDioptres
            true
        }
        SeriesController(context).run(focus)
        assertEquals(listOf(10f, 5f, 0f), shown)
    }

    @Test
    fun `a focus point is where the camera focuses now if focus is automatic`() = runTest {
        val series = SeriesController(context(focus))
        series.onNear()
        assertEquals(2f, series.state.value.near)
        assertNull(series.state.value.far)
    }

    @Test
    fun `the files of a series share a base name`() = runTest {
        val context = context()
        val series = SeriesController(context)
        series.run(exposure)
        val names = context.shots.map { it.second!! }
        assertEquals(listOf("1", "2", "3"), names.map { it.substringAfter('_') })
        assertEquals(1, names.map { it.substringBefore('_') }.distinct().size)
        assertTrue(names[0], names[0].matches(Regex("[0-9a-f]{16}_1")))

        context.shots.clear()
        series.run(exposure)
        assertFalse(context.shots[0].second == names[0])
    }

    @Test
    fun `a name with the time is not used once photos are private`() = runTest {
        val standard = exposure.copy(privacy = PrivacyLevel.STANDARD)
        val context = context(standard)
        context.onShoot = {
            context.settings.settings.value = exposure
            true
        }
        SeriesController(context).run(standard)
        val names = context.shots.map { it.second!! }
        assertTrue(names[0], names[0].startsWith("IMG_") && names[0].endsWith("_1"))
        assertTrue("$names", names.drop(1).none { it.startsWith("IMG_") })
    }

    @Test
    fun `flash is off during the series and everything returns afterwards`() = runTest {
        for (works in listOf(true, false)) {
            val context = context()
            context.setControls { CaptureControls(zoom = 2f, flash = FlashMode.ON, evIndex = 3) }
            val before = context.camera.controls
            context.onShoot = {
                assertEquals(FlashMode.OFF, context.camera.controls.flash)
                assertEquals(2f, context.camera.controls.zoom)
                assertEquals(2f, context.camera.controls.manual.focusDioptres)
                works
            }
            SeriesController(context).run(exposure)
            assertEquals(before, context.camera.controls)
        }
    }

    @Test
    fun `an exposure measured with the light on is measured again without it`() = runTest {
        val context = context()
        context.setControls { copy(flash = FlashMode.TORCH) }
        val run = launch { SeriesController(context).run(exposure) }
        runCurrent()
        assertEquals(FlashMode.OFF, engine.controls.flash)
        engine.readings.value = CameraReadings(iso = 800, shutterNs = 50_000_000, focusDioptres = 2f)
        run.join()
        assertEquals(ManualExposure(800, 50_000_000), context.shots[1].first!!.exposure)
    }

    @Test
    fun `stopping keeps the photo in progress and says how many there are`() = runTest {
        val context = context()
        val series = SeriesController(context)
        series.stop()
        val taking = CompletableDeferred<Boolean>()
        context.onShoot = { if (context.shots.size == 2) taking.await() else true }
        val run = launch { series.run(exposure) }
        runCurrent()
        assertTrue(series.state.value.isRunning)
        assertEquals(SeriesProgress(done = 1, total = 3), series.state.value.progress)

        series.stop()
        runCurrent()
        assertTrue(series.state.value.isRunning && series.state.value.isStopping)
        taking.complete(true)
        run.join()
        assertEquals(2, context.shots.size)
        assertEquals(listOf<CaptureMessage>(CaptureMessage.Note(R.string.series_stopped, listOf(2, 3))), context.messages)
        assertEquals(SeriesState(), series.state.value)
    }

    @Test
    fun `a photo that fails ends the series`() = runTest {
        val context = context()
        context.onShoot = { context.shots.size < 2 }
        SeriesController(context).run(exposure)
        assertEquals(2, context.shots.size)
        assertEquals(listOf<CaptureMessage>(CaptureMessage.Note(R.string.series_failed, listOf(1, 3))), context.messages)
    }

    @Test
    fun `without knowing the exposure there is no series`() = runTest {
        engine.readings.value = null
        val context = context()
        val series = SeriesController(context)
        series.run(exposure)
        assertEquals(0, context.shots.size)
        assertEquals(listOf<CaptureMessage>(CaptureMessage.Note(R.string.series_not_ready)), context.messages)
        assertFalse(series.state.value.isRunning)
    }

    @Test
    fun `setup is remembered`() = runTest {
        val context = context()
        SeriesController(context).onSetup { it.copy(series = SeriesKind.FOCUS, focusShots = 9) }
        runCurrent()
        assertEquals(exposure.copy(series = SeriesKind.FOCUS, focusShots = 9), context.settings.settings.value)
    }

    private val saver = FakeSaver()

    private fun TestScope.started(settings: AppSettings): CaptureViewModel {
        val viewModel = CaptureViewModel(
            engine, saver, FakeVideoSaver(), FakeSettings(settings), FakeLocation(), { true }, FakeEncoder, FakeSeriesHost(),
        )
        backgroundScope.launch { viewModel.state.collect {} }
        viewModel.startIn(CaptureMode.PRO)
        viewModel.onStart()
        runCurrent()
        return viewModel
    }

    @Test
    fun `the timer counts down once`() = runTest {
        val viewModel = started(exposure.copy(timerSeconds = 3))
        viewModel.onShutter()
        advanceTimeBy(2_900)
        assertEquals(0, engine.captures)
        advanceTimeBy(200)
        runCurrent()
        assertEquals(3, engine.captures)
        assertEquals(listOf("1", "2", "3"), saver.jobs.map { it.name!!.substringAfter('_') })
    }

    @Test
    fun `the next photo waits until there is room`() = runTest {
        engine.exposure = CompletableDeferred()
        val viewModel = started(exposure)
        viewModel.onShutter()
        runCurrent()
        saver.busy.value = true
        engine.exposure!!.complete(Unit)
        runCurrent()
        assertEquals(1, engine.captures)
        assertTrue(viewModel.state.value.shutterEnabled)
        saver.busy.value = false
        runCurrent()
        assertEquals(3, engine.captures)
    }

    @Test
    fun `leaving finishes the photo in progress and ends the series`() = runTest {
        engine.exposure = CompletableDeferred()
        val viewModel = started(exposure)
        viewModel.onFlash(FlashMode.ON)
        viewModel.onShutter()
        runCurrent()
        viewModel.onStop()
        runCurrent()
        assertEquals(EngineState.Previewing, engine.state.value)
        engine.exposure!!.complete(Unit)
        runCurrent()
        assertEquals(EngineState.Closed, engine.state.value)
        assertEquals(1, saver.jobs.size)
        assertEquals(CaptureMessage.Note(R.string.series_stopped, listOf(1, 3)), viewModel.state.value.message)
        assertEquals(FlashMode.ON, viewModel.state.value.controls.flash)
    }
}
