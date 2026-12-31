// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.feature.capture

import android.graphics.Bitmap
import io.github.loupgarou911xd.camera.core.camera.CameraEngine
import io.github.loupgarou911xd.camera.core.camera.CameraReadings
import io.github.loupgarou911xd.camera.core.camera.CaptureMode
import io.github.loupgarou911xd.camera.core.camera.CapturedFrame
import io.github.loupgarou911xd.camera.core.camera.EngineState
import io.github.loupgarou911xd.camera.core.camera.Facing
import io.github.loupgarou911xd.camera.core.camera.FailureReason
import io.github.loupgarou911xd.camera.core.camera.FakeCameraEngine
import io.github.loupgarou911xd.camera.core.camera.FlashMode
import io.github.loupgarou911xd.camera.core.camera.ImageData
import io.github.loupgarou911xd.camera.core.camera.ManualControls
import io.github.loupgarou911xd.camera.core.camera.ManualExposure
import io.github.loupgarou911xd.camera.core.camera.SessionConfig
import io.github.loupgarou911xd.camera.core.camera.StillRequest
import io.github.loupgarou911xd.camera.core.camera.WhiteBalance
import io.github.loupgarou911xd.camera.core.camera.testLens
import io.github.loupgarou911xd.camera.core.media.PhotoJob
import io.github.loupgarou911xd.camera.core.media.PhotoSource
import io.github.loupgarou911xd.camera.core.media.SaveResult
import io.github.loupgarou911xd.camera.core.settings.AppSettings
import io.github.loupgarou911xd.camera.core.settings.PrivacyLevel
import io.github.loupgarou911xd.camera.core.settings.RawChoice
import io.github.loupgarou911xd.camera.core.settings.SeriesKind
import io.github.loupgarou911xd.camera.core.settings.StillFormat
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class StarTrailsTest {
    private val lens = testLens().copy(shutterMaxNs = 32 * SECOND)
    private val short = testLens(id = "1", facing = Facing.FRONT).copy(shutterMaxNs = SECOND / 5)
    private val engine = FakeCameraEngine(listOf(lens, short)).apply {
        readings.value = CameraReadings(iso = 1_600, shutterNs = 100_000_000, focusDioptres = 2f)
    }
    private val trails = AppSettings(series = SeriesKind.STAR_TRAILS, trailMinutes = 15)
    private val host = FakeSeriesHost()
    private val store = FakeStore()
    private lateinit var context: FakeShotContext
    private lateinit var series: SeriesController

    /** Remembers what is done with the pictures instead of drawing them. */
    private class FakeStore : TrailStore {
        val events = mutableListOf<String>()
        var leftover: String? = null
        var addFails = false
        var keepFails = false
        var adding: CompletableDeferred<Unit>? = null

        override fun begin() = object : TrailPicture {
            private var shots = 0
            override val view: Bitmap? = null

            override suspend fun add(source: PhotoSource, rotation: Int, mirrored: Boolean) {
                adding?.await()
                if (addFails) throw IOException("Unreadable")
                shots++
            }

            override suspend fun keep() {
                if (keepFails) throw IOException("No space")
                events += "keep $shots"
            }

            override fun take(): PhotoSource? =
                if (shots == 0) null else PhotoSource.Jpeg(ByteArray(shots)).also { events += "take $shots" }

            override fun discard() {
                events += "discard"
            }
        }

        override fun leftover() = leftover?.let { name ->
            object : TrailLeftover {
                override suspend fun take() = if (name == "broken") null else PhotoSource.Jpeg(ByteArray(7))
                override fun discard() {
                    events += "discard $name"
                }
            }
        }
    }

    @Before
    fun setUp() = Dispatchers.setMain(StandardTestDispatcher())

    @After
    fun tearDown() = Dispatchers.resetMain()

    private suspend fun TestScope.prepare(settings: AppSettings = trails) {
        engine.open(
            SessionConfig(lens.id, CaptureMode.PRO, StillFormat.JPEG, null),
        )
        context = FakeShotContext(backgroundScope, engine, lens, settings = FakeSettings(settings), host = host)
        series = SeriesController(context, store, testScheduler.timeSource)
        runCurrent()
    }

    private suspend fun TestScope.start(settings: AppSettings = trails): Job {
        prepare(settings)
        return launch { series.run(settings) }.also { runCurrent() }
    }

    private fun TestScope.shots(count: Int, seconds: Long = 30) = repeat(count) {
        advanceTimeBy(seconds * 1_000)
        engine.emitFrame()
        runCurrent()
    }

    private fun note(text: Int, vararg args: Any) = CaptureMessage.Note(text, args.toList())

    @Test
    fun `trails need a lens with long exposures`() = runTest {
        prepare()
        assertTrue(series.takesOver(trails))
        assertTrue(SeriesKind.STAR_TRAILS in seriesKinds(lens.copy(shutterMaxNs = 4 * SECOND)))
        assertFalse(SeriesKind.STAR_TRAILS in seriesKinds(lens.copy(shutterMaxNs = 4 * SECOND - 1)))
        context.cameras.value = context.camera.copy(lens = short)
        assertFalse(series.takesOver(trails))
    }

    @Test
    fun `shots start long and focused far away, and give the dial back afterwards`() = runTest {
        prepare(AppSettings())
        val before = ManualControls(focusDioptres = 3f, whiteBalance = WhiteBalance.Temperature(4_000))
        context.setControls { copy(manual = before) }
        series.onSetup { it.copy(series = SeriesKind.STAR_TRAILS) }
        runCurrent()
        assertEquals(before.copy(ManualExposure(400, 30 * SECOND), 0f), context.camera.controls.manual)

        // The lens allows more, and other values are free too.
        val changed = ManualControls(ManualExposure(800, 32 * SECOND), 1f)
        context.setControls { copy(manual = changed) }
        runCurrent()
        assertEquals(changed, context.camera.controls.manual)

        series.onSetup { it.copy(series = SeriesKind.EXPOSURE) }
        runCurrent()
        assertEquals(before, context.camera.controls.manual)
    }

    @Test
    fun `a lens with less time uses all of it`() = runTest {
        prepare(AppSettings())
        context.cameras.value = context.camera.copy(lens = lens.copy(shutterMaxNs = 8 * SECOND))
        series.onSetup { it.copy(series = SeriesKind.STAR_TRAILS) }
        runCurrent()
        assertEquals(8 * SECOND, context.camera.controls.manual.exposure!!.shutterNs)
    }

    @Test
    fun `the dial is left alone outside pro and on other lenses`() = runTest {
        prepare(AppSettings())
        context.cameras.value = context.camera.copy(mode = CaptureMode.PHOTO)
        series.onSetup { it.copy(series = SeriesKind.STAR_TRAILS) }
        runCurrent()
        assertEquals(ManualControls(), context.camera.controls.manual)
        context.cameras.value = context.camera.copy(mode = CaptureMode.PRO)
        runCurrent()
        assertEquals(30 * SECOND, context.camera.controls.manual.exposure!!.shutterNs)
        context.cameras.value = context.camera.copy(lens = short)
        runCurrent()
        assertEquals(ManualControls(), context.camera.controls.manual)
    }

    @Test
    fun `everything is fixed during the series and returns afterwards`() = runTest {
        prepare()
        context.setControls { copy(flash = FlashMode.TORCH, manual = manual.copy(exposure = ManualExposure(800, 32 * SECOND))) }
        val before = context.camera.controls
        series.onRotation(90)
        val run = launch { series.run(trails) }
        runCurrent()
        val fixed = ManualControls(ManualExposure(800, 32 * SECOND), 0f, WhiteBalance.Locked)
        assertEquals(90 to fixed, engine.seriesRequest!!.deviceRotation to engine.seriesRequest!!.manual)
        assertEquals(FlashMode.OFF, engine.controls.flash)
        series.stop()
        run.join()
        assertNull(engine.seriesRequest)
        assertEquals(before, context.camera.controls)
    }

    @Test
    fun `the screen follows the series`() = runTest {
        val run = start()
        assertEquals(TrailProgress(shots = 0, seconds = 0, totalSeconds = 900), series.state.value.trail)
        shots(3)
        assertEquals(TrailProgress(shots = 3, seconds = 90, totalSeconds = 900), series.state.value.trail)
        series.stop()
        run.join()
        assertEquals(SeriesState(), series.state.value)
    }

    @Test
    fun `the time ends the series after the exposure in progress`() = runTest {
        val run = start()
        shots(29, seconds = 31)
        assertTrue(run.isActive)
        // 899 s have passed.
        advanceTimeBy(20_000)
        runCurrent()
        assertTrue(run.isActive)
        engine.emitFrame()
        engine.emitFrame()
        run.join()
        assertEquals(listOf(30), context.saved.map { (it.source as PhotoSource.Jpeg).bytes.size })
        assertEquals(listOf(note(R.string.trails_saved, 30)), context.messages)
    }

    @Test
    fun `without a time limit only the user ends it`() = runTest {
        val run = start(trails.copy(trailMinutes = 0))
        assertNull(series.state.value.trail!!.totalSeconds)
        shots(200)
        assertTrue(run.isActive)
        series.stop()
        run.join()
        assertEquals(listOf(note(R.string.trails_saved, 200)), context.messages)
    }

    @Test
    fun `a copy is kept every ten shots and removed once the photo is saved`() = runTest {
        val run = start()
        shots(21)
        assertEquals(listOf("keep 10", "keep 20"), store.events)
        series.stop()
        run.join()
        assertEquals(listOf("keep 10", "keep 20", "take 21", "discard"), store.events)
    }

    @Test
    fun `a copy that cannot be written does not end the series`() = runTest {
        store.keepFails = true
        val run = start()
        shots(11)
        assertTrue(run.isActive)
        series.stop()
        run.join()
        assertEquals(1, context.saved.size)
    }

    @Test
    fun `whatever ends the series saves one photo and says why`() = runTest {
        val ends = listOf<Pair<Int, () -> Unit>>(
            R.string.trails_saved to { series.stop() },
            R.string.trails_left to {
                series.stop()
                context.cameras.value = context.camera.copy(isOpen = false)
            },
            R.string.trails_lost_camera to { engine.interruptSeries(FailureReason.DISCONNECTED) },
            R.string.trails_hot to { host.heat.value = Heat.CRITICAL },
        )
        for ((message, end) in ends) {
            host.heat.value = Heat.FINE
            val run = start()
            shots(2)
            end()
            run.join()
            assertEquals(listOf(note(message, 2)), context.messages)
            assertEquals(1, context.saved.size)
        }
    }

    @Test
    fun `a hot phone goes on until it is critical`() = runTest {
        val run = start()
        shots(1)
        host.heat.value = Heat.HOT
        shots(2)
        assertTrue(run.isActive)
        host.heat.value = Heat.CRITICAL
        run.join()
        assertEquals(listOf(note(R.string.trails_hot, 3)), context.messages)
    }

    @Test
    fun `a phone that is hot already is mentioned before the start`() = runTest {
        host.heat.value = Heat.HOT
        val run = start()
        assertEquals(listOf(TrailWarning.HEAT), series.state.value.question)
        series.onAnswer(start = true)
        runCurrent()
        shots(1)
        series.stop()
        run.join()
        assertEquals(1, context.saved.size)
    }

    @Test
    fun `the reason is given even if there is nothing to save`() = runTest {
        val ends = listOf<Pair<Int, () -> Unit>>(
            R.string.trails_nothing to { series.stop() },
            R.string.trails_nothing_hot to { host.heat.value = Heat.CRITICAL },
            R.string.trails_nothing_camera to { engine.interruptSeries(FailureReason.DEVICE_ERROR) },
        )
        for ((message, end) in ends) {
            host.heat.value = Heat.FINE
            val run = start()
            end()
            run.join()
            assertEquals(listOf(note(message)), context.messages)
            assertEquals(0, context.saved.size)
        }
    }

    @Test
    fun `space and battery are checked after every shot`() = runTest {
        val ends = listOf(
            R.string.trails_space to { host.freeBytes = 1_000_000 },
            R.string.trails_battery to { host.batteryPercent = 4 },
        )
        for ((message, change) in ends) {
            host.freeBytes = Long.MAX_VALUE
            host.batteryPercent = 80
            val run = start()
            shots(1)
            change()
            assertTrue(run.isActive)
            shots(1)
            run.join()
            assertEquals(listOf(note(message, 2)), context.messages)
            assertEquals(1, context.saved.size)
        }
    }

    @Test
    fun `an empty battery is no problem while charging, and an unknown one never is`() = runTest {
        host.batteryPercent = 4
        host.isCharging = true
        val run = start()
        shots(1)
        host.isCharging = false
        host.batteryPercent = null
        shots(1)
        assertTrue(run.isActive)
        series.stop()
        run.join()
    }

    @Test
    fun `without a finished shot nothing is saved`() = runTest {
        val ends = listOf<Pair<Int, () -> Unit>>(
            R.string.trails_nothing to { series.stop() },
            R.string.trails_nothing_camera to { engine.interruptSeries(FailureReason.DEVICE_ERROR) },
        )
        for ((message, end) in ends) {
            store.events.clear()
            val run = start()
            end()
            run.join()
            assertEquals(emptyList<Any>(), context.saved)
            assertEquals(listOf(note(message)), context.messages)
            assertEquals(listOf("discard"), store.events)
        }
    }

    @Test
    fun `a shot that has arrived is not lost by stopping`() = runTest {
        val run = start()
        shots(1)
        store.adding = CompletableDeferred()
        engine.emitFrame()
        runCurrent()
        series.stop()
        runCurrent()
        assertTrue(series.state.value.isStopping)
        store.adding!!.complete(Unit)
        run.join()
        assertEquals(listOf(note(R.string.trails_saved, 2)), context.messages)
    }

    @Test
    fun `the photo does not wait for a camera that is slow to stop`() = runTest {
        prepare()
        val slow = object : CameraEngine by engine {
            override fun captureContinuously(request: StillRequest) = flow {
                try {
                    emitAll(engine.captureContinuously(request))
                } finally {
                    withContext(NonCancellable) { delay(20_000) }
                }
            }
        }
        val slowly = object : ShotContext by context {
            override val engine = slow
        }
        series = SeriesController(slowly, store, testScheduler.timeSource)
        val run = launch { series.run(trails) }
        runCurrent()
        shots(2)
        series.stop()
        runCurrent()
        assertEquals(1, context.saved.size)
        assertTrue("The camera is not ready for more yet", series.state.value.isRunning)
        run.join()
        assertFalse(series.state.value.isRunning)
    }

    @Test
    fun `a shot that cannot be used ends the series`() = runTest {
        val run = start()
        shots(1)
        store.addFails = true
        shots(1)
        run.join()
        assertEquals(listOf(note(R.string.trails_failed, 1)), context.messages)
        assertEquals(1, context.saved.size)
    }

    @Test
    fun `a shot without a photo is skipped`() = runTest {
        val run = start()
        engine.emitFrame(CapturedFrame(photo = null, raw = null, 0, mirrored = false, result = null))
        shots(1)
        series.stop()
        run.join()
        assertEquals(listOf(note(R.string.trails_saved, 1)), context.messages)
    }

    @Test
    fun `the photo follows the settings from when the series began`() = runTest {
        val before = trails.copy(keepTrailShots = true, format = StillFormat.WEBP, quality = 80, folderUri = "content://folder")
        val run = start(before)
        shots(1)
        context.settings.settings.value =
            before.copy(privacy = PrivacyLevel.STANDARD, format = StillFormat.PNG, quality = 90, folderUri = null)
        engine.emitFrame(CapturedFrame(ImageData.Jpeg(ByteArray(0)), null, 90, mirrored = true, result = null))
        runCurrent()
        series.stop()
        run.join()
        assertEquals(3, context.saved.size)
        for (saved in context.saved) {
            assertEquals(PrivacyLevel.PRIVATE, saved.privacy)
            assertEquals(StillFormat.WEBP to 80, saved.format to saved.quality)
            assertEquals("content://folder", saved.folderUri)
        }
        val job = context.saved.last()
        assertEquals("The picture is upright already", 0 to false, job.rotation to job.mirrored)
        assertTrue(job.name!!, job.name!!.matches(Regex("[0-9a-f]{16}")))
    }

    @Test
    fun `every shot is kept if the photo cannot be saved`() = runTest {
        prepare()
        val fails = object : ShotContext by context {
            override suspend fun save(job: PhotoJob) = SaveResult.Failed(outOfSpace = true)
        }
        series = SeriesController(fails, store, testScheduler.timeSource)
        val run = launch { series.run(trails) }
        runCurrent()
        shots(12)
        series.stop()
        run.join()
        // Also the last two, which came after the regular copy.
        assertEquals(listOf("keep 10", "take 12", "keep 12"), store.events)
        assertEquals("The saver has said what is wrong", emptyList<CaptureMessage>(), context.messages)
    }

    @Test
    fun `the separate shots can be kept`() = runTest {
        val run = start(trails.copy(keepTrailShots = true))
        shots(2)
        series.stop()
        run.join()
        val names = context.saved.map { it.name!! }
        val base = names.last()
        assertEquals(listOf("${base}_1", "${base}_2", base), names)
    }

    @Test
    fun `the space for separate shots follows their number and kind`() {
        // 12 million pixels, so 6 MB for a photo and 24.4 MB for a RAW file.
        val quarter = trails.copy(keepTrailShots = true)
        assertEquals(TrailNeeds(shots = 30, bytes = 30 * 6_000_000L), trailNeeds(quarter, lens, 30 * SECOND))
        assertEquals(60, trailNeeds(quarter, lens, 15 * SECOND).shots)
        assertEquals("Per hour", 120, trailNeeds(quarter.copy(trailMinutes = 0), lens, 30 * SECOND).shots)
        val raw = 4_032L * 3_024 * 2
        assertEquals(30 * (6_000_000 + raw), trailNeeds(quarter.copy(raw = RawChoice.WITH_PHOTO), lens, 30 * SECOND).bytes)
        assertEquals(
            30 * 6_000_000L,
            trailNeeds(quarter.copy(raw = RawChoice.WITH_PHOTO), lens.copy(raw = false, rawSize = null), 30 * SECOND).bytes,
        )
        assertEquals(30 * 36_000_000L, trailNeeds(quarter.copy(format = StillFormat.PNG), lens, 30 * SECOND).bytes)
        assertEquals(0, trailNeeds(trails, lens, 30 * SECOND).bytes)
    }

    @Test
    fun `a low battery or little space has to be accepted first`() = runTest {
        host.batteryPercent = 25
        host.freeBytes = 300_000_000
        val run = start(trails.copy(keepTrailShots = true))
        assertEquals(listOf(TrailWarning.BATTERY, TrailWarning.SPACE), series.state.value.question)
        assertNull(engine.seriesRequest)
        series.onAnswer(start = true)
        runCurrent()
        assertEquals(emptyList<TrailWarning>(), series.state.value.question)
        assertTrue(engine.seriesRequest != null)
        series.stop()
        run.join()

        for (refuse in listOf({ series.onAnswer(start = false) }, { series.stop() })) {
            val refused = start()
            assertEquals(listOf(TrailWarning.BATTERY), series.state.value.question)
            refuse()
            refused.join()
            assertEquals(SeriesState(), series.state.value)
            assertEquals(emptyList<CaptureMessage>(), context.messages)
        }
        host.isCharging = true
        val charging = start()
        assertTrue(engine.seriesRequest != null)
        series.stop()
        charging.join()
    }

    @Test
    fun `raw alone cannot become a picture`() = runTest {
        val only = trails.copy(raw = RawChoice.ONLY)
        start(only).join()
        assertEquals(listOf(note(R.string.trails_need_photo)), context.messages)
        assertNull(engine.seriesRequest)
    }

    @Test
    fun `a leftover is offered once`() = runTest {
        store.leftover = "old"
        prepare()
        assertTrue(series.state.value.hasLeftover)
        series.onLeftover(save = true)
        series.onLeftover(save = true)
        runCurrent()
        assertFalse(series.state.value.hasLeftover)
        assertEquals(listOf(7), context.saved.map { (it.source as PhotoSource.Jpeg).bytes.size })
        assertNull(context.saved.single().metadata)
        assertEquals(listOf("discard old"), store.events)
    }

    @Test
    fun `a leftover can be discarded, and an unreadable one is`() = runTest {
        store.leftover = "old"
        prepare()
        series.onLeftover(save = false)
        runCurrent()
        assertEquals(emptyList<Any>(), context.saved)
        assertEquals(listOf("discard old"), store.events)

        store.leftover = "broken"
        prepare()
        series.onLeftover(save = true)
        runCurrent()
        assertEquals(emptyList<Any>(), context.saved)
        assertEquals(listOf<CaptureMessage>(CaptureMessage.SaveFailed), context.messages)
        assertEquals("discard broken", store.events.last())
    }

    @Test
    fun `a leftover is not offered on the lock screen`() = runTest {
        store.leftover = "old"
        context = FakeShotContext(backgroundScope, engine, lens, settings = FakeSettings(trails), host = host)
        context.cameras.value = context.camera.copy(isLocked = true)
        series = SeriesController(context, store, testScheduler.timeSource)
        runCurrent()
        assertFalse(series.state.value.hasLeftover)
        series.onLeftover(save = false)
        runCurrent()
        assertEquals(emptyList<String>(), store.events)
    }

    @Test
    fun `leaving the app saves the picture before the camera closes`() = runTest {
        val saver = FakeSaver()
        val viewModel = CaptureViewModel(
            engine, saver, FakeVideoSaver(), FakeSettings(trails), FakeLocation(), { true }, FakeEncoder, host,
        )
        backgroundScope.launch { viewModel.state.collect {} }
        viewModel.startIn(CaptureMode.PRO)
        viewModel.onStart()
        runCurrent()
        viewModel.onShutter()
        runCurrent()
        assertTrue(viewModel.state.value.series.isRunning && engine.seriesRequest != null)
        viewModel.onStop()
        runCurrent()
        assertEquals(EngineState.Closed, engine.state.value)
        assertFalse(viewModel.state.value.series.isRunning)
        assertEquals(note(R.string.trails_nothing), viewModel.state.value.message)
    }

    private companion object {
        const val SECOND = 1_000_000_000L
    }
}
