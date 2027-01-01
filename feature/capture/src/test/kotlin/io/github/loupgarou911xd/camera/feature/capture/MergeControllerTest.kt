// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.feature.capture

import androidx.lifecycle.viewModelScope
import io.github.loupgarou911xd.camera.core.camera.CameraReadings
import io.github.loupgarou911xd.camera.core.camera.CaptureMode
import io.github.loupgarou911xd.camera.core.camera.CapturedFrame
import io.github.loupgarou911xd.camera.core.camera.EngineState
import io.github.loupgarou911xd.camera.core.camera.FailureReason
import io.github.loupgarou911xd.camera.core.camera.FakeCameraEngine
import io.github.loupgarou911xd.camera.core.camera.FlashMode
import io.github.loupgarou911xd.camera.core.camera.ImageData
import io.github.loupgarou911xd.camera.core.camera.Lamps
import io.github.loupgarou911xd.camera.core.camera.WhiteBalance
import io.github.loupgarou911xd.camera.core.camera.testLens
import io.github.loupgarou911xd.camera.core.media.PhotoSource
import io.github.loupgarou911xd.camera.core.media.SaveResult
import io.github.loupgarou911xd.camera.core.settings.AppSettings
import io.github.loupgarou911xd.camera.core.settings.MergeChoice
import io.github.loupgarou911xd.camera.core.settings.PrivacyLevel
import io.github.loupgarou911xd.camera.core.settings.SettingsRepository
import io.github.loupgarou911xd.camera.core.settings.StillFormat
import java.nio.ByteBuffer
import kotlin.coroutines.CoroutineContext
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.InternalCoroutinesApi
import kotlinx.coroutines.MainCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestDispatcher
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
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class MergeControllerTest {
    private val dark = CameraReadings(iso = 3_200, shutterNs = 62_500_000, focusDioptres = 1.5f)
    private val bright = CameraReadings(iso = 100, shutterNs = 5_000_000, focusDioptres = 1.5f)
    private val lens = testLens()
    private val engine = FakeCameraEngine(listOf(lens))
    private val saver = FakeSaver()
    private val settings = FakeSettings()
    private val merge = FakeMerge()

    /** Counts shots instead of merging them. */
    private class FakeMerge : ShotMerge {
        var stacks = 0
        var closed = 0
        var discarded = 0
        var fails = false
        var adding: CompletableDeferred<Unit>? = null
        val looks = mutableListOf<Look>()
        val majorities = mutableListOf<Boolean>()
        override val shotTime = MutableStateFlow<Duration?>(null)

        override fun begin(majority: Boolean) = object : ShotStack {
            init {
                stacks++
                majorities += majority
            }

            override var shots = 0

            override suspend fun add(frame: CapturedFrame) {
                adding?.await()
                frame.close()
                closed++
                if (fails) throw OutOfMemoryError("test")
                shots++
            }

            override fun picture(look: Look): PhotoSource {
                looks += look
                return PhotoSource.Jpeg(byteArrayOf(shots.toByte()))
            }

            override fun discard() {
                discarded++
            }
        }
    }

    /** Like the main thread of a phone: nothing waits for its turn, also not what follows a delay. */
    @OptIn(InternalCoroutinesApi::class)
    private class ImmediateMain(test: TestDispatcher) : MainCoroutineDispatcher(), Delay {
        private val clock = test as Delay

        override val immediate get() = this

        override fun isDispatchNeeded(context: CoroutineContext) = false

        override fun dispatch(context: CoroutineContext, block: Runnable) = block.run()

        override fun invokeOnTimeout(timeMillis: Long, block: Runnable, context: CoroutineContext) =
            clock.invokeOnTimeout(timeMillis, block, context)

        override fun scheduleResumeAfterDelay(timeMillis: Long, continuation: CancellableContinuation<Unit>) {
            val resume = Runnable { with(continuation) { resumeUndispatched(Unit) } }
            val scheduled = clock.invokeOnTimeout(timeMillis, resume, continuation.context)
            continuation.invokeOnCancellation { scheduled.dispose() }
        }
    }

    @Before
    fun setUp() = Dispatchers.setMain(StandardTestDispatcher())

    @After
    fun tearDown() = Dispatchers.resetMain()

    private fun TestScope.started(
        engine: FakeCameraEngine = this@MergeControllerTest.engine,
        forOtherApp: Boolean = false,
        settings: SettingsRepository = this@MergeControllerTest.settings,
    ): CaptureViewModel {
        val viewModel = CaptureViewModel(
            engine, saver, FakeVideoSaver(), settings, FakeLocation(), { true }, FakeEncoder, FakeSeriesHost(), merge, testScheduler.timeSource,
        )
        backgroundScope.launch { viewModel.state.collect {} }
        if (forOtherApp) viewModel.useOnly(CaptureMode.PHOTO)
        viewModel.onStart()
        runCurrent()
        return viewModel
    }

    private fun TestScope.see(readings: CameraReadings, ms: Long = 1_100) {
        engine.readings.value = readings
        runCurrent()
        advanceTimeBy(ms)
        runCurrent()
    }

    private fun TestScope.shots(count: Int, everyMs: Long = 70) = repeat(count) {
        advanceTimeBy(everyMs)
        if (engine.seriesRequest != null) engine.emitFrame()
        runCurrent()
    }

    private val PhotoSource?.mergedShots get() = (this as PhotoSource.Jpeg).bytes.single().toInt()

    @Test
    fun `the moon lights up after a second of darkness and goes out in light`() = runTest {
        val viewModel = started()
        assertTrue(viewModel.state.value.merge.isOffered)
        see(dark, ms = 900)
        assertFalse(viewModel.state.value.merge.isActive)
        assertFalse(engine.config!!.forMerging)
        see(dark, ms = 200)
        assertTrue(viewModel.state.value.merge.isActive)
        assertTrue(engine.config!!.forMerging)
        see(bright)
        assertFalse(viewModel.state.value.merge.isActive)
        assertFalse(engine.config!!.forMerging)
    }

    @Test
    fun `flickering light does not restart the camera`() = runTest {
        started()
        val before = engine.config
        repeat(10) {
            see(dark, ms = 600)
            see(bright, ms = 300)
        }
        assertTrue("The camera was restarted", engine.config === before)
    }

    @Test
    fun `on and off do not ask for darkness`() = runTest {
        val viewModel = started()
        viewModel.merge.onMerge(MergeChoice.NIGHT)
        runCurrent()
        assertTrue(viewModel.state.value.merge.isActive && engine.config!!.forMerging)
        viewModel.merge.onMerge(MergeChoice.OFF)
        see(dark, ms = 3_000)
        assertFalse(viewModel.state.value.merge.isActive || engine.config!!.forMerging)
        assertEquals(MergeChoice.OFF, settings.settings.value.merge)
    }

    @Test
    fun `flash that is on wins and automatic flash gives way`() = runTest {
        settings.settings.value = AppSettings(merge = MergeChoice.NIGHT)
        val viewModel = started()
        for ((flash, isActive) in listOf(FlashMode.AUTO to true, FlashMode.ON to false, FlashMode.TORCH to false, FlashMode.OFF to true)) {
            viewModel.onFlash(flash)
            runCurrent()
            assertEquals("$flash", isActive, viewModel.state.value.merge.isActive)
        }
    }

    @Test
    fun `it is offered only where it works`() = runTest {
        settings.settings.value = AppSettings(merge = MergeChoice.NIGHT)
        val viewModel = started()
        viewModel.onMode(CaptureMode.PRO)
        runCurrent()
        assertFalse(viewModel.state.value.merge.isOffered || viewModel.state.value.merge.isActive)
        assertFalse(started(FakeCameraEngine(listOf(lens.copy(manualSensor = false)))).state.value.merge.isOffered)
        assertFalse(started(FakeCameraEngine(listOf(lens)), forOtherApp = true).state.value.merge.isOffered)
    }

    private fun TestScope.nightPhoto(choice: MergeChoice = MergeChoice.NIGHT, readings: CameraReadings = dark): CaptureViewModel {
        settings.settings.value = settings.settings.value.copy(merge = choice)
        val viewModel = started()
        see(readings)
        viewModel.onShutter()
        runCurrent()
        return viewModel
    }

    @Test
    fun `one press takes all shots alike and saves one photo`() = runTest {
        val viewModel = nightPhoto()
        val request = engine.seriesRequest!!
        val plan = NightPlanner.plan(dark, isStill = false, lens)!!
        assertEquals(plan.exposure, request.manual!!.exposure)
        assertEquals(1.5f, request.manual!!.focusDioptres)
        assertEquals(WhiteBalance.Locked, request.manual!!.whiteBalance)
        assertTrue(request.plain)
        shots(plan.shots - 1)
        assertTrue(viewModel.state.value.merge.isRunning)
        assertTrue(viewModel.state.value.merge.progress!! in 0.5f..1f)
        assertEquals(0, saver.jobs.size)
        shots(1)
        assertFalse(viewModel.state.value.merge.isRunning)
        assertEquals(plan.shots, saver.jobs.single().source.mergedShots)
        assertNull(engine.seriesRequest)
        assertNull(viewModel.state.value.message)
        assertTrue(viewModel.state.value.shutterEnabled)
    }

    @Test
    fun `slow shots in the hand are still all used`() = runTest {
        nightPhoto()
        assertEquals(12, NightPlanner.plan(dark, isStill = false, lens)!!.shots)
        shots(12, everyMs = 500)
        assertEquals(12, saver.jobs.single().source.mergedShots)
    }

    @Test
    fun `it ends after six seconds of shots even if they come slowly`() = runTest {
        nightPhoto()
        shots(6, everyMs = 1_000)
        assertEquals(0, saver.jobs.size)
        advanceTimeBy(1_100)
        runCurrent()
        assertEquals(6, saver.jobs.single().source.mergedShots)
    }

    @Test
    fun `time for getting ready does not cost shots`() = runTest {
        nightPhoto()
        advanceTimeBy(1_600)
        val planned = NightPlanner.plan(dark, isStill = false, lens)!!.shots
        shots(planned, everyMs = 180)
        assertEquals(planned, saver.jobs.single().source.mergedShots)
    }

    private fun TestScope.lieStill(viewModel: CaptureViewModel) = repeat(40) {
        viewModel.merge.onGyroscope(0.005f, 0f, 0f, testScheduler.currentTime * 1_000_000 - 800_000_000L + it * 20_000_000L)
    }

    @Test
    fun `without a first shot an ordinary photo follows after four seconds and one exposure, whatever the kind`() = runTest {
        for ((choice, isStill, waitMs) in listOf(
            Triple(MergeChoice.NIGHT, false, 4_067L), Triple(MergeChoice.NIGHT, true, 5_000L), Triple(MergeChoice.HDR, false, 4_062L),
        )) {
            val before = engine.captures
            settings.settings.value = AppSettings(merge = choice)
            val viewModel = started()
            see(dark)
            if (isStill) lieStill(viewModel)
            viewModel.onShutter()
            runCurrent()
            advanceTimeBy(waitMs - 50)
            runCurrent()
            assertEquals("$choice, still $isStill: too early", before, engine.captures)
            advanceTimeBy(100)
            runCurrent()
            assertEquals("$choice, still $isStill: an ordinary photo is tried", before + 1, engine.captures)
            viewModel.onStop()
            advanceTimeBy(500)
            runCurrent()
        }
    }

    @Test
    fun `lying still a first shot after four and a half seconds is used`() = runTest {
        settings.settings.value = AppSettings(merge = MergeChoice.NIGHT)
        val viewModel = started()
        see(dark)
        lieStill(viewModel)
        viewModel.onShutter()
        runCurrent()
        assertEquals(1_000_000_000L, engine.seriesRequest!!.manual!!.exposure!!.shutterNs)
        shots(1, everyMs = 4_500)
        viewModel.onShutter()
        runCurrent()
        assertEquals(1, saver.jobs.single().source.mergedShots)
        assertEquals(0, engine.captures)
    }

    @Test
    fun `only the lamps count that are seen once focus and exposure have come to rest`() = runTest {
        for (choice in listOf(MergeChoice.NIGHT, MergeChoice.HDR)) for (settled in listOf(null, Lamps.HZ_50)) {
            val preview = if (settled == null) Lamps.HZ_50 else null
            val light = CameraReadings(iso = 800, shutterNs = 66_666_666, focusDioptres = 1.5f)
            engine.settled = light.copy(lamps = settled)
            val viewModel = nightPhoto(choice, light.copy(lamps = preview))
            val shutter = engine.seriesRequest!!.manual!!.exposure!!.shutterNs
            assertEquals("$choice, $preview and then $settled", if (settled == null) 66_666_666 else 60_000_000, shutter)
            viewModel.onStop()
            advanceTimeBy(500)
            runCurrent()
        }
    }

    @Test
    fun `the photo waits if the moon restarts the camera at the end of the timer`() = runTest {
        settings.settings.value = AppSettings(timerSeconds = 3)
        val viewModel = started()
        see(bright)
        viewModel.onShutter()
        advanceTimeBy(1_500)
        val slow = CompletableDeferred<Unit>().also { engine.opening = it }
        see(dark)
        advanceTimeBy(1_000)
        runCurrent()
        assertNull("Nothing failed", viewModel.state.value.message)
        slow.complete(Unit)
        runCurrent()
        assertTrue(viewModel.state.value.merge.isRunning)
        val planned = NightPlanner.plan(dark, isStill = false, lens)!!.shots
        shots(planned)
        assertEquals(planned, saver.jobs.single().source.mergedShots)
    }

    @Test
    fun `whatever ends it early, the shots so far become the photo`() = runTest {
        val ends = listOf<Pair<String, (CaptureViewModel) -> Unit>>(
            "press" to { it.onShutter() },
            "leaving" to { it.onStop() },
            "camera" to { engine.interruptSeries(FailureReason.DISCONNECTED) },
            "movement" to { viewModel -> viewModel.merge.onGyroscope(2f, 0f, 0f, 1_000_000_000) },
        )
        for ((name, end) in ends) {
            saver.jobs.clear()
            val viewModel = nightPhoto()
            shots(2)
            end(viewModel)
            advanceTimeBy(500)
            runCurrent()
            assertEquals(name, 2, saver.jobs.single().source.mergedShots)
            viewModel.onStop()
            advanceTimeBy(500)
            runCurrent()
        }
    }

    @Test
    fun `the photo survives a screen that is gone for good`() = runTest {
        settings.settings.value = AppSettings(merge = MergeChoice.NIGHT)
        // The real settings come from a file and never answer at once.
        val slow = object : SettingsRepository by settings {
            override val settings = this@MergeControllerTest.settings.settings.onEach { delay(5) }
        }
        val viewModel = started(settings = slow)
        see(dark)
        viewModel.onShutter()
        advanceTimeBy(20)
        shots(2)
        viewModel.onStop()
        viewModel.viewModelScope.cancel()
        advanceTimeBy(500)
        runCurrent()
        assertEquals(2, saver.jobs.single().source.mergedShots)
    }

    @Test
    fun `without a single shot an ordinary photo is tried`() = runTest {
        val viewModel = nightPhoto()
        engine.interruptSeries(FailureReason.DEVICE_ERROR)
        runCurrent()
        assertEquals("The camera still works", 1, engine.captures)
        assertEquals(1, saver.jobs.size)
        assertFalse(viewModel.state.value.merge.isRunning)
        assertEquals(1, merge.discarded)
    }

    @Test
    fun `pressing at once still gives a photo`() = runTest {
        val viewModel = nightPhoto()
        viewModel.onShutter()
        runCurrent()
        assertEquals(1, saver.jobs.size)
    }

    @Test
    fun `too little memory gives an ordinary photo and says so`() = runTest {
        merge.fails = true
        val viewModel = nightPhoto()
        shots(1)
        assertEquals(1, engine.captures)
        assertEquals(1, saver.jobs.size)
        assertEquals(CaptureMessage.Note(R.string.merge_no_memory), viewModel.state.value.message)
        assertEquals(1, merge.discarded)
    }

    @Test
    fun `an ordinary photo is taken if the camera cannot deliver for merging`() = runTest {
        engine.refusesMerging = true
        nightPhoto()
        assertNull(engine.seriesRequest)
        assertEquals(1, engine.captures)
        assertEquals(1, saver.jobs.size)
    }

    @Test
    fun `the next photo can follow while the last one is being saved`() = runTest {
        saver.pending = CompletableDeferred()
        val viewModel = nightPhoto()
        shots(15)
        assertTrue(viewModel.state.value.shutterEnabled)
        viewModel.onShutter()
        runCurrent()
        assertTrue(engine.seriesRequest != null)
        saver.result = SaveResult.Saved("content://2", usedFallbackFolder = false)
        shots(15)
        saver.pending!!.complete(Unit)
        runCurrent()
        assertEquals(2, saver.jobs.size)
        assertEquals(2, viewModel.state.value.shots.size)
        saver.busy.value = true
        runCurrent()
        assertFalse(viewModel.state.value.shutterEnabled)
    }

    @Test
    fun `nothing else can restart the camera meanwhile`() = runTest {
        val viewModel = nightPhoto()
        shots(2)
        val config = engine.config
        viewModel.onMode(CaptureMode.VIDEO)
        viewModel.onFlipCamera()
        viewModel.onZoom(3f)
        engine.readings.value = bright
        settings.settings.value = settings.settings.value.copy(histogram = true)
        advanceTimeBy(300)
        runCurrent()
        assertTrue(engine.config === config)
        assertEquals(1f, viewModel.state.value.controls.zoom)
        assertEquals(EngineState.Previewing, engine.state.value)
    }

    @Test
    fun `details add up the exposure and leave nothing when private`() = runTest {
        settings.settings.value = AppSettings(privacy = PrivacyLevel.STANDARD)
        nightPhoto()
        val exposure = NightPlanner.plan(dark, isStill = false, lens)!!.exposure
        repeat(15) {
            advanceTimeBy(70)
            if (engine.seriesRequest != null) {
                engine.emitFrame(
                    CapturedFrame(
                        ImageData.Jpeg(ByteArray(0)), null, 90, mirrored = false, result = null, exposureNs = exposure.shutterNs,
                    ),
                )
            }
            runCurrent()
        }
        val job = saver.jobs.single()
        assertEquals(exposure.shutterNs * job.source.mergedShots, job.metadata!!.exposureNs)
        assertEquals(90, job.rotation)
    }

    @Test
    fun `a phone lying still takes longer shots`() = runTest {
        settings.settings.value = AppSettings(merge = MergeChoice.NIGHT)
        val viewModel = started()
        see(dark)
        lieStill(viewModel)
        viewModel.onShutter()
        runCurrent()
        assertEquals(NightPlanner.plan(dark, isStill = true, lens)!!.exposure, engine.seriesRequest!!.manual!!.exposure)
    }

    @Test
    fun `most shots decide only in a night photo taken lying still`() = runTest {
        for ((choice, isStill) in listOf(MergeChoice.NIGHT to true, MergeChoice.NIGHT to false, MergeChoice.HDR to true, MergeChoice.HDR to false)) {
            merge.majorities.clear()
            settings.settings.value = AppSettings(merge = choice)
            val viewModel = started()
            see(dark)
            // Without a gyroscope, nothing is ever heard of it.
            if (isStill) lieStill(viewModel)
            viewModel.onShutter()
            runCurrent()
            assertEquals("$choice, still $isStill", listOf(choice == MergeChoice.NIGHT && isStill), merge.majorities)
            viewModel.onStop()
            advanceTimeBy(5_000)
            runCurrent()
        }
    }

    @Test
    fun `a phone taken up between the press and the plan gets the plan for the hand`() = runTest {
        settings.settings.value = AppSettings(merge = MergeChoice.NIGHT)
        val viewModel = started()
        see(dark)
        lieStill(viewModel)
        val rest = CompletableDeferred<Unit>().also { engine.settling = it }
        viewModel.onShutter()
        runCurrent()
        viewModel.merge.onGyroscope(0.3f, 0f, 0f, testScheduler.currentTime * 1_000_000)
        rest.complete(Unit)
        runCurrent()
        assertEquals(NightPlanner.plan(dark, isStill = false, lens)!!.exposure, engine.seriesRequest!!.manual!!.exposure)
        assertEquals(listOf(false), merge.majorities)
        shots(5, everyMs = 1_000)
        assertEquals(0, saver.jobs.size)
        // Lying still, it would go on for ten seconds.
        advanceTimeBy(2_100)
        runCurrent()
        assertEquals(1, saver.jobs.size)
    }

    /** Just dark enough: 6 shots, of 0.53 s lying still and of 1/15 s in the hand. */
    private val dim = CameraReadings(iso = 1_600, shutterNs = 33_000_000, focusDioptres = 1.5f)

    private val CaptureViewModel.seconds get() = state.value.merge.seconds

    private fun TestScope.ready(choice: MergeChoice, readings: CameraReadings): CaptureViewModel {
        settings.settings.value = AppSettings(merge = choice)
        return started().also { see(readings) }
    }

    @Test
    fun `the expected time follows from the plan`() = runTest {
        assertEquals("12 shots of 1/15 s", 1, ready(MergeChoice.NIGHT, dark).seconds)
        assertNull("0.4 s", ready(MergeChoice.NIGHT, dim).seconds)
        assertNull(ready(MergeChoice.HDR, dark).seconds)
        assertNull(ready(MergeChoice.OFF, dark).seconds)
        assertNull("Not known", ready(MergeChoice.NIGHT, CameraReadings(null, null, null)).seconds)
    }

    @Test
    fun `the expected time changes when the phone is put down and taken up`() = runTest {
        val viewModel = ready(MergeChoice.NIGHT, dim)
        val states = mutableListOf<MergeState>()
        backgroundScope.launch { viewModel.merge.state.collect { states += it } }
        runCurrent()
        val config = engine.config
        lieStill(viewModel)
        runCurrent()
        assertEquals(3, viewModel.seconds)
        viewModel.merge.onGyroscope(0.3f, 0f, 0f, testScheduler.currentTime * 1_000_000)
        runCurrent()
        assertNull(viewModel.seconds)
        advanceTimeBy(1_000)
        lieStill(viewModel)
        runCurrent()
        assertEquals(3, viewModel.seconds)
        // The gyroscope falls silent.
        advanceTimeBy(500)
        runCurrent()
        assertNull(viewModel.seconds)
        assertEquals("Only what is seen counts", listOf(null, 3, null, 3, null), states.map { it.seconds })
        assertSame("The camera was restarted", config, engine.config)
    }

    @Test
    fun `slow merging makes the next photo take longer, on every screen`() = runTest {
        val viewModel = nightPhoto()
        shots(12, everyMs = 300)
        assertEquals(300.milliseconds, merge.shotTime.value)
        assertEquals("12 shots of 0.3 s", 4, viewModel.seconds)
        assertEquals(4, started().seconds)
        merge.shotTime.value = 3.seconds
        runCurrent()
        assertEquals("No longer than the limit in the hand", 6, viewModel.seconds)
        lieStill(viewModel)
        runCurrent()
        assertEquals("No longer than the limit lying still", 10, viewModel.seconds)
    }

    @Test
    fun `a photo that ends at its limit counts`() = runTest {
        nightPhoto()
        shots(6, everyMs = 1_000)
        advanceTimeBy(1_100)
        runCurrent()
        assertEquals(1, saver.jobs.size)
        assertEquals(1.seconds, merge.shotTime.value)
    }

    @Test
    fun `a photo that ends at its limit counts with an immediate main thread`() {
        // As on a phone, where whoever waits for the end goes on before the one who ended it.
        val clock = StandardTestDispatcher()
        Dispatchers.setMain(ImmediateMain(clock))
        runTest(clock.scheduler) {
            nightPhoto()
            shots(6, everyMs = 1_000)
            advanceTimeBy(1_100)
            runCurrent()
            assertEquals(1, saver.jobs.size)
            assertEquals(1.seconds, merge.shotTime.value)
        }
    }

    @Test
    fun `a photo that is stopped early or is an HDR photo tells nothing about the time`() = runTest {
        merge.shotTime.value = 200.milliseconds
        for (count in 1..3) {
            val viewModel = nightPhoto()
            shots(count, everyMs = 900)
            viewModel.onShutter()
            runCurrent()
            assertEquals("$count shots", 200.milliseconds, merge.shotTime.value)
            viewModel.onStop()
            advanceTimeBy(500)
            runCurrent()
        }
        hdrPhoto(whitePercent = 8)
        shots(6, everyMs = 300)
        assertEquals(200.milliseconds, merge.shotTime.value)
    }

    @Test
    fun `a single shot tells nothing about the time`() = runTest {
        nightPhoto()
        shots(1)
        advanceTimeBy(6_100)
        runCurrent()
        assertEquals(1, saver.jobs.single().source.mergedShots)
        assertNull(merge.shotTime.value)
    }

    @Test
    fun `long exposures do not count as slow merging`() = runTest {
        for ((before, after) in listOf(null to null, 200.milliseconds to 200.milliseconds, 2.seconds to 550.milliseconds)) {
            merge.shotTime.value = before
            val viewModel = ready(MergeChoice.NIGHT, dim)
            lieStill(viewModel)
            viewModel.onShutter()
            runCurrent()
            // Exposed for 0.53 s each.
            shots(6, everyMs = 550)
            assertEquals("$before", after, merge.shotTime.value)
            viewModel.onStop()
            advanceTimeBy(500)
            runCurrent()
        }
    }

    @Test
    fun `while the shots are taken the time is the one of their plan`() = runTest {
        val viewModel = ready(MergeChoice.NIGHT, dim)
        lieStill(viewModel)
        runCurrent()
        assertEquals(3, viewModel.seconds)
        // It gets darker just before the press.
        engine.settled = dark
        viewModel.onShutter()
        runCurrent()
        assertEquals("12 shots of 1 s, but no longer than the limit", 10, viewModel.seconds)
        // The camera now reports what was set by hand, and the phone is touched.
        engine.readings.value = dim
        viewModel.merge.onGyroscope(0.3f, 0f, 0f, testScheduler.currentTime * 1_000_000)
        shots(2, everyMs = 300)
        assertEquals(10, viewModel.seconds)
        viewModel.onShutter()
        runCurrent()
        assertNull(viewModel.seconds)
    }

    private val usual = CameraReadings(iso = 800, shutterNs = 20_000_000, focusDioptres = 1.5f)

    /** Shows the live picture for a while: a share of white in black, or grey. */
    private fun TestScope.show(viewModel: CaptureViewModel, whitePercent: Int?, ms: Int = 1_100) {
        viewModel.merge.contrast.background = StandardTestDispatcher(testScheduler)
        repeat(ms / 100) {
            viewModel.context.liveFrames.offer {
                LumaFrame(10, 10, 10, ByteBuffer.wrap(ByteArray(100) { if (whitePercent == null) 120 else if (it < whitePercent) -1 else 5 }))
            }
            runCurrent()
            advanceTimeBy(100)
        }
        runCurrent()
    }

    private val CaptureViewModel.next get() = state.value.merge.next

    @Test
    fun `auto chooses by the scene and night wins`() = runTest {
        val viewModel = started()
        see(usual)
        assertNull(viewModel.next)
        show(viewModel, whitePercent = 10)
        assertEquals(MergeKind.HDR, viewModel.next)
        val forMerging = engine.config!!
        assertTrue(forMerging.forMerging && forMerging.liveFrames)
        see(dark)
        assertEquals(MergeKind.NIGHT, viewModel.next)
        see(usual)
        assertEquals(MergeKind.HDR, viewModel.next)
        assertSame("Both need the same pictures", forMerging, engine.config)
        advanceTimeBy(5_000)
        show(viewModel, whitePercent = null, ms = 1_600)
        assertNull(viewModel.next)
        assertFalse(engine.config!!.forMerging)
    }

    @Test
    fun `light by hand switches HDR off and automatic flash gives way`() = runTest {
        for (choice in listOf(MergeChoice.AUTO, MergeChoice.HDR)) {
            settings.settings.value = AppSettings(merge = choice)
            val viewModel = started()
            see(usual)
            show(viewModel, whitePercent = 10)
            for ((flash, kind) in listOf(FlashMode.AUTO to MergeKind.HDR, FlashMode.ON to null, FlashMode.TORCH to null)) {
                viewModel.onFlash(flash)
                runCurrent()
                if (kind != null || choice == MergeChoice.HDR) assertEquals("$choice $flash", kind, viewModel.next)
                if (kind == null) assertNull("$choice $flash", viewModel.next)
            }
            viewModel.onStop()
            runCurrent()
        }
    }

    private fun TestScope.hdrPhoto(readings: CameraReadings = usual, whitePercent: Int? = null): CaptureViewModel {
        settings.settings.value = settings.settings.value.copy(merge = MergeChoice.HDR)
        val viewModel = started()
        see(readings)
        if (whitePercent != null) show(viewModel, whitePercent)
        viewModel.onShutter()
        runCurrent()
        return viewModel
    }

    @Test
    fun `an HDR photo is made of equally dark shots`() = runTest {
        for ((white, stops) in listOf(3 to 1, 8 to 2, 20 to 3)) {
            saver.jobs.clear()
            val viewModel = hdrPhoto(whitePercent = white)
            val plan = HdrPlanner.plan(usual, white / 100f, lens)!!
            assertEquals(stops, plan.stops)
            val request = engine.seriesRequest!!
            assertEquals(plan.exposure, request.manual!!.exposure)
            assertEquals(1.5f, request.manual!!.focusDioptres)
            assertEquals(WhiteBalance.Locked, request.manual!!.whiteBalance)
            assertTrue(request.plain)
            shots(plan.shots - 1)
            assertTrue(viewModel.state.value.merge.isRunning)
            shots(1)
            assertFalse(viewModel.state.value.merge.isRunning)
            assertEquals(plan.shots, saver.jobs.single().source.mergedShots)
            assertEquals(Look.Hdr(stops), merge.looks.last())
            viewModel.onStop()
            runCurrent()
        }
    }

    @Test
    fun `HDR by hand works without live pictures and in the dark`() = runTest {
        engine.refusesLiveFrames = true
        for (readings in listOf(usual, dark, bright.copy(iso = 200))) {
            saver.jobs.clear()
            val viewModel = hdrPhoto(readings)
            assertEquals(MergeKind.HDR, viewModel.next)
            shots(8)
            assertEquals(4, saver.jobs.single().source.mergedShots)
            assertEquals(Look.Hdr(1), merge.looks.last())
            viewModel.onStop()
            runCurrent()
        }
    }

    @Test
    fun `focus and exposure come to rest before the shots`() = runTest {
        val settling = CompletableDeferred<Unit>().also { engine.settling = it }
        engine.settled = usual.copy(iso = 400, focusDioptres = 3f)
        hdrPhoto(whitePercent = 8)
        assertNull("Focus still moves", engine.seriesRequest)
        settling.complete(Unit)
        runCurrent()
        val request = engine.seriesRequest!!
        assertEquals(3f, request.manual!!.focusDioptres)
        assertEquals(HdrPlanner.plan(engine.settled!!, 0.08f, lens)!!.exposure, request.manual!!.exposure)
    }

    @Test
    fun `leaving while focus still moves gives one photo`() = runTest {
        val settling = CompletableDeferred<Unit>().also { engine.settling = it }
        val viewModel = hdrPhoto(whitePercent = 8)
        viewModel.onStop()
        settling.complete(Unit)
        advanceTimeBy(500)
        runCurrent()
        assertEquals(1, saver.jobs.size)
        assertFalse(viewModel.state.value.merge.isRunning)
    }

    @Test
    fun `without an aid the photo gets its best form back`() = runTest {
        settings.settings.value = AppSettings(format = StillFormat.HEIC, histogram = true)
        val viewModel = started()
        assertFalse(engine.config!!.liveFramesOptional)
        viewModel.aids.onHistogram(false)
        runCurrent()
        assertTrue(engine.config!!.liveFrames && engine.config!!.liveFramesOptional)
    }

    @Test
    fun `HDR ends two seconds after the first shot`() = runTest {
        hdrPhoto(whitePercent = 8)
        shots(6, everyMs = 700)
        assertEquals(3, saver.jobs.single().source.mergedShots)
    }

    @Test
    fun `an ordinary photo is taken if the camera cannot expose any less`() = runTest {
        hdrPhoto(CameraReadings(lens.isoMin, lens.shutterMinNs, 1.5f))
        assertNull(engine.seriesRequest)
        assertEquals(1, saver.jobs.size)
        assertEquals(1, engine.captures)
    }

    @Test
    fun `the kind of a photo is fixed when it starts`() = runTest {
        settings.settings.value = AppSettings(timerSeconds = 3)
        val viewModel = started()
        see(usual)
        viewModel.onShutter()
        // The contrast begins during the timer.
        show(viewModel, whitePercent = 8, ms = 2_000)
        assertEquals(MergeKind.HDR, viewModel.next)
        advanceTimeBy(1_100)
        runCurrent()
        // And darkness while the shots are taken.
        engine.readings.value = dark
        shots(6, everyMs = 250)
        assertEquals(6, saver.jobs.single().source.mergedShots)
        assertEquals(listOf<Look>(Look.Hdr(2)), merge.looks)
        assertEquals(0, engine.captures)
        assertNull(viewModel.state.value.message)
    }

    @Test
    fun `live pictures are asked for only when needed and never cost the photo anything`() = runTest {
        val viewModel = started()
        assertTrue(engine.config!!.liveFrames && engine.config!!.liveFramesOptional)
        val before = engine.config
        for (on in listOf(true, false)) {
            viewModel.aids.onHistogram(on)
            runCurrent()
            assertSame("Live pictures are there already", before, engine.config)
        }
        viewModel.merge.onMerge(MergeChoice.OFF)
        runCurrent()
        assertFalse(engine.config!!.liveFrames)
        viewModel.aids.onHistogram(true)
        runCurrent()
        assertTrue(engine.config!!.liveFrames && !engine.config!!.liveFramesOptional)
        viewModel.aids.onHistogram(false)
        viewModel.merge.onMerge(MergeChoice.AUTO)
        runCurrent()
        assertTrue(engine.config!!.liveFrames)
        viewModel.onMode(CaptureMode.PRO)
        runCurrent()
        assertFalse(engine.config!!.liveFrames)
    }

    @Test
    fun `an aid that is switched on gets its live pictures even if they cost something`() = runTest {
        engine.refusesLiveFrames = true
        val viewModel = started()
        viewModel.aids.onHistogram(true)
        runCurrent()
        assertFalse(engine.config!!.liveFramesOptional)
    }
}
