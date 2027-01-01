// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.feature.capture

import android.media.TestImage
import android.view.KeyEvent
import androidx.lifecycle.viewModelScope
import io.github.loupgarou911xd.camera.core.camera.CameraReadings
import io.github.loupgarou911xd.camera.core.camera.CaptureControls
import io.github.loupgarou911xd.camera.core.camera.CaptureMode
import io.github.loupgarou911xd.camera.core.camera.CapturedFrame
import io.github.loupgarou911xd.camera.core.camera.EngineException
import io.github.loupgarou911xd.camera.core.camera.EngineState
import io.github.loupgarou911xd.camera.core.camera.FailureReason
import io.github.loupgarou911xd.camera.core.camera.FakeCameraEngine
import io.github.loupgarou911xd.camera.core.camera.FlashMode
import io.github.loupgarou911xd.camera.core.camera.ImageData
import io.github.loupgarou911xd.camera.core.camera.Lamps
import io.github.loupgarou911xd.camera.core.camera.LensCapabilities
import io.github.loupgarou911xd.camera.core.camera.LensChoice
import io.github.loupgarou911xd.camera.core.camera.ManualControls
import io.github.loupgarou911xd.camera.core.camera.ManualExposure
import io.github.loupgarou911xd.camera.core.camera.SessionConfig
import io.github.loupgarou911xd.camera.core.camera.StillRequest
import io.github.loupgarou911xd.camera.core.camera.WhiteBalance
import io.github.loupgarou911xd.camera.core.camera.testLens
import io.github.loupgarou911xd.camera.core.imaging.Attitude
import io.github.loupgarou911xd.camera.core.imaging.Strip
import io.github.loupgarou911xd.camera.core.imaging.Turns
import io.github.loupgarou911xd.camera.core.imaging.YuvPicture
import io.github.loupgarou911xd.camera.core.imaging.turnBetween
import io.github.loupgarou911xd.camera.core.media.DngWriter
import io.github.loupgarou911xd.camera.core.media.EncodedPhoto
import io.github.loupgarou911xd.camera.core.media.FileNamer
import io.github.loupgarou911xd.camera.core.media.ImageEncoder
import io.github.loupgarou911xd.camera.core.media.PhotoJob
import io.github.loupgarou911xd.camera.core.media.PhotoMetadata
import io.github.loupgarou911xd.camera.core.media.PhotoSaver
import io.github.loupgarou911xd.camera.core.media.PhotoSource
import io.github.loupgarou911xd.camera.core.media.QueuedPhotoSaver
import io.github.loupgarou911xd.camera.core.media.RawSource
import io.github.loupgarou911xd.camera.core.settings.AppSettings
import io.github.loupgarou911xd.camera.core.settings.PixelSize
import io.github.loupgarou911xd.camera.core.settings.PrivacyLevel
import io.github.loupgarou911xd.camera.core.settings.StillFormat
import java.time.Clock
import java.time.Instant
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs
import kotlin.time.Duration.Companion.minutes
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.plus
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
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
class PanoramaControllerTest {
    /** One upright photo is 62 degrees wide, and the next is due after 21. */
    private val lens = testLens()
    private val readings = CameraReadings(iso = 100, shutterNs = 20_000_000, focusDioptres = 1.5f)
    private val host = FakeSeriesHost()
    private val turning = MutableSharedFlow<Turned>(extraBufferCapacity = 64)
    private val join = FakeJoin()

    /** Where the phone looks. The turns cross the jump from 180 to -180 degrees. */
    private var yaw = 165f
    private val seen = mutableListOf<Turned>()

    private class Asked(val request: StillRequest, val controls: CaptureControls, val yaw: Float, val atMs: Long)

    private val asked = mutableListOf<Asked>()
    private var open = 0
    private var mostOpen = 0

    /** From the request to the photo. The exposure begins after [startMs]. */
    private var photoMs = 100L
    private var startMs = 10L
    private var exposureNs = 4_000_000L
    private var failsAt = -1
    private var picture: (Attitude) -> YuvPicture? = { null }

    private inner class FakeJoin : ShotJoin {
        inner class Fake(val view: LensView) : Joining {
            val yaws = mutableListOf<Float>()
            val rolls = mutableListOf<Float>()
            var discarded = false
            var used = false

            override suspend fun add(frame: CapturedFrame, attitude: Attitude): Boolean {
                check(!used && !discarded && !isAdding) { "Not now" }
                isAdding = true
                try {
                    delay(joinMs)
                    if (lacksMemory(this)) throw OutOfMemoryError("test")
                    if (yaws.size == refusesAt) return false
                    yaws += attitude.yaw
                    rolls += attitude.roll
                    return true
                } finally {
                    isAdding = false
                }
            }

            override val degrees get() = covers
            override fun strip() = if (yaws.isEmpty()) null else Strip(yaws.size, 1, IntArray(yaws.size))

            override fun picture(isReduced: Boolean): PhotoSource {
                used = true
                return PhotoSource.Made({ error("Not drawn") }, takesAllRoom = true, isReduced, onClose = ::discard)
            }

            override fun discard() {
                discarded = true
            }
        }

        val begun = mutableListOf<Fake>()
        var joinMs = 50L
        var refusesAt = -1
        var covers = 100f
        var lacksMemory: (Fake) -> Boolean = { false }
        private var isAdding = false

        override fun begin(view: LensView) = Fake(view).also { begun += it }
    }

    @Before
    fun setUp() = Dispatchers.setMain(StandardTestDispatcher())

    @After
    fun tearDown() = Dispatchers.resetMain()

    private fun TestScope.now() = 1_000_000_000L + testScheduler.currentTime * 1_000_000

    private fun TestScope.engineFor(lens: LensCapabilities = this@PanoramaControllerTest.lens) = FakeCameraEngine(listOf(lens)).also {
        it.readings.value = readings
        it.photo = { request -> photo(it, request) }
    }

    private suspend fun TestScope.photo(engine: FakeCameraEngine, request: StillRequest): CapturedFrame {
        asked += Asked(request, engine.controls, yaw, testScheduler.currentTime)
        val number = asked.size - 1
        val started = now() + startMs * 1_000_000
        delay(photoMs)
        if (number == failsAt) throw EngineException(FailureReason.DEVICE_ERROR)
        open++
        mostOpen = maxOf(mostOpen, open)
        val drawn = picture(yawAt(started + exposureNs / 2))
        return CapturedFrame(ImageData.Yuv(drawn?.let(::TestImage) ?: TestImage()) { open-- }, null, 90, false, null, started, exposureNs)
    }

    private fun yawAt(timeNs: Long) = seen.minBy { abs(it.timeNs - timeNs) }.attitude

    private fun TestScope.move(attitude: Attitude) {
        val turned = Turned(attitude, now())
        seen += turned
        turning.tryEmit(turned)
        runCurrent()
    }

    /** Turns the phone, or holds it still with a [speed] of 0 for [ms]. */
    private fun TestScope.turn(by: Float, speed: Float = 12f, ms: Long = (abs(by) / speed * 1_000).toLong()) {
        repeat((ms / 20).toInt()) {
            yaw += by * 20 / ms
            move(Attitude.of(yaw, 0f, 0f))
            advanceTimeBy(20)
            runCurrent()
        }
    }

    private inner class Alone(scope: TestScope, lens: LensCapabilities, shotJoin: ShotJoin, showsAll: Boolean = false) {
        val engine = scope.engineFor(lens)
        /** With [showsAll], the state is brought up to date at once, so that nothing it says is skipped. */
        private val shown = scope.backgroundScope.let { if (showsAll) it + UnconfinedTestDispatcher(scope.testScheduler) else it }
        val context = FakeShotContext(shown, engine, mode = CaptureMode.PANORAMA, host = host)
        val panorama = PanoramaController(context, shotJoin)
        val states = mutableListOf<PanoramaState>().also { all -> if (showsAll) shown.launch { panorama.state.collect(all::add) } }
        lateinit var job: Job

        val isRunning get() = job.isActive
        val panoramas get() = context.saved.filter { it.source is PhotoSource.Made }
    }

    /** The controller alone, with the shutter pressed. */
    private suspend fun TestScope.pressed(
        lens: LensCapabilities = this@PanoramaControllerTest.lens,
        shotJoin: ShotJoin = join,
        showsAll: Boolean = false,
    ): Alone {
        host.turning = turning
        val alone = Alone(this, lens, shotJoin, showsAll)
        alone.context.metadata = PhotoMetadata(100, exposureNs, 1.8f, 5f, Instant.EPOCH, null)
        alone.engine.open(SessionConfig(lens.id, CaptureMode.PANORAMA, StillFormat.JPEG, null))
        alone.job = backgroundScope.launch { alone.panorama.run() }
        runCurrent()
        return alone
    }

    /** Nothing may be left open, whether or not it was saved. */
    private fun Alone.assertClean() {
        assertFalse("Still running", isRunning || panorama.isRunning || panorama.state.value.isRunning)
        for (job in context.saved) job.source?.close()
        assertEquals("Frames left open", 0, open)
        assertTrue("Joinings left", join.begun.all { it.discarded })
        assertTrue("At most two photos are in memory", mostOpen <= 2)
        assertEquals(CaptureControls(), engine.controls)
    }

    private fun PhotoJob.isPanorama() = source is PhotoSource.Made

    @Test
    fun `a whole turn to either side gives one photo of all shots`() = runTest {
        for (side in listOf(1f, -1f)) {
            asked.clear()
            join.begun.clear()
            val alone = pressed()
            val afterPress = Instant.now()
            Thread.sleep(2)
            turn(150f * side)
            advanceTimeBy(500)
            runCurrent()
            val job = alone.context.saved.single()
            assertTrue(job.isPanorama())
            assertTrue("The time of the press", job.metadata!!.takenAt > Instant.EPOCH && job.metadata!!.takenAt <= afterPress)
            assertEquals("One exposure", exposureNs, job.metadata!!.exposureNs)
            assertEquals("Already upright", listOf(0, false, null), listOf(job.rotation, job.mirrored, job.tilt))
            val joined = join.begun.single()
            assertEquals(LensView(2_500f, 4_000, 3_000), joined.view)
            assertTrue("${asked.size} photos", asked.size in 6..8)
            assertEquals(asked.size, joined.yaws.size)
            // The last one may come early, to complete the turn.
            for ((a, b) in joined.yaws.dropLast(1).zipWithNext()) assertEquals(20.6f * side, turnBetween(a, b), 1.5f)
            assertTrue("As the sensor lies in the phone", joined.rolls.all { abs(it - 90) < 0.1f })
            assertEquals(emptyList<CaptureMessage>(), alone.context.messages)
            assertEquals(0, alone.context.shots.size)
            alone.assertClean()
        }
    }

    @Test
    fun `the state shows the way and is empty afterwards`() = runTest {
        val alone = pressed()
        assertTrue(alone.panorama.state.value.isOffered && alone.panorama.state.value.isRunning)
        turn(50f)
        val state = alone.panorama.state.value
        assertEquals(Direction.RIGHT, state.advice!!.direction)
        assertTrue(state.advice.covered > 80)
        assertEquals("One for each photo", 3, state.strip!!.width)
        alone.panorama.onEnd()
        advanceTimeBy(500)
        runCurrent()
        assertEquals(PanoramaState(isOffered = true), alone.panorama.state.value)
        alone.assertClean()
    }

    @Test
    fun `every photo is taken alike`() = runTest {
        val alone = pressed()
        turn(150f)
        advanceTimeBy(500)
        runCurrent()
        val fixed = ManualControls(ManualExposure(400, 5_000_000), 1.5f, WhiteBalance.Locked)
        for (photo in asked) {
            assertEquals(fixed, photo.request.manual)
            assertEquals("The preview too, or the lens would move between the photos", fixed, photo.controls.manual)
        }
        assertEquals(listOf(fixed, null), alone.context.holds)
        alone.assertClean()
    }

    @Test
    fun `a lens without manual exposure is held by its locks`() = runTest {
        val alone = pressed(lens.copy(manualSensor = false))
        turn(50f)
        alone.panorama.stop()
        advanceTimeBy(500)
        runCurrent()
        assertTrue(asked.size > 1 && asked.all { it.controls.manual == ManualControls(lock = true) })
        assertEquals(listOf(ManualControls(lock = true), null), alone.context.holds)
        assertTrue(alone.context.saved.single().isPanorama())
    }

    @Test
    fun `nothing is fixed before focus and exposure have come to rest`() = runTest {
        host.turning = turning
        val alone = Alone(this, lens, join)
        alone.engine.open(SessionConfig(lens.id, CaptureMode.PANORAMA, StillFormat.JPEG, null))
        val settling = CompletableDeferred<Unit>().also { alone.engine.settling = it }
        alone.engine.settled = readings.copy(focusDioptres = 3f)
        alone.job = backgroundScope.launch { alone.panorama.run() }
        turn(2f)
        assertEquals(0, alone.context.holds.size + asked.size)
        settling.complete(Unit)
        turn(2f)
        assertEquals(3f, asked.single().request.manual!!.focusDioptres)
        alone.panorama.stop()
        advanceTimeBy(500)
        runCurrent()
        alone.assertClean()
    }

    /** The allowed speed is 14 degrees per second at 1/200 s and 7 at 1/100 s. */
    @Test
    fun `only the lamps count that are seen at rest, and the allowed speed follows the shutter`() = runTest {
        host.turning = turning
        for (settled in listOf(null, Lamps.HZ_50)) {
            asked.clear()
            val alone = Alone(this, lens, join, showsAll = true)
            alone.engine.open(SessionConfig(lens.id, CaptureMode.PANORAMA, StillFormat.JPEG, null))
            alone.engine.readings.value = readings.copy(lamps = if (settled == null) Lamps.HZ_50 else null)
            alone.engine.settled = readings.copy(lamps = settled)
            alone.job = backgroundScope.launch { alone.panorama.run() }
            runCurrent()
            turn(40f, speed = 10f)
            val expected = if (settled == null) ManualExposure(400, 5_000_000) else ManualExposure(200, 10_000_000)
            assertTrue("$settled", asked.size > 1 && asked.all { it.request.manual!!.exposure == expected })
            assertEquals("$settled", settled != null, alone.states.any { it.advice?.hint == Hint.SLOWER })
            alone.panorama.stop()
            advanceTimeBy(500)
            runCurrent()
            alone.assertClean()
        }
    }

    @Test
    fun `the controls are let go only after the last photo`() = runTest {
        photoMs = 600
        val alone = pressed()
        turn(22f)
        assertEquals(2, asked.size)
        alone.panorama.stop()
        runCurrent()
        assertEquals("A photo is on its way", 1, alone.context.holds.size)
        assertTrue(alone.panorama.isRunning)
        turn(0f, ms = 1_000)
        assertNull(alone.context.holds.last())
        assertEquals("It still counts", 2, join.begun.single().yaws.size)
        alone.assertClean()
    }

    @Test
    fun `the middle of the exposure counts`() = runTest {
        photoMs = 400
        startMs = 100
        exposureNs = 200_000_000
        pressed()
        turn(60f)
        val joined = join.begun.single().yaws
        assertTrue(joined.size >= 3)
        for ((photo, yaw) in asked.zip(joined)) {
            assertEquals("0.2 s after it was asked for", yawAt(1_000_000_000L + (photo.atMs + 200) * 1_000_000).yaw, yaw, 0.01f)
        }
    }

    @Test
    fun `without a common clock the moment of the request counts`() = runTest {
        photoMs = 400
        val alone = pressed(lens.copy(hasSensorClock = false))
        turn(60f)
        val joined = join.begun.single().yaws
        assertTrue(joined.size >= 3)
        for ((photo, yaw) in asked.zip(joined)) assertEquals(0f, turnBetween(photo.yaw, yaw), 0.01f)
        assertTrue(alone.isRunning)
    }

    @Test
    fun `a photo stamped ahead of the motion data waits for them, but not for ever`() = runTest {
        photoMs = 5
        startMs = 23
        exposureNs = 0
        val alone = pressed()
        turn(0.24f)
        // The photo is there, and the motion data end before its exposure.
        assertEquals(1, open)
        turn(0f, ms = 40)
        advanceTimeBy(200)
        runCurrent()
        assertEquals(yawAt(1_000_000_000L + 23_000_000).yaw, join.begun.single().yaws.single(), 0.01f)
        alone.panorama.stop()
        advanceTimeBy(500)
        runCurrent()
        alone.assertClean()

        startMs = 60_000
        val late = pressed()
        turn(2f)
        advanceTimeBy(500)
        runCurrent()
        assertEquals("The newest has to do", 1, join.begun.last().yaws.size)
        late.panorama.stop()
        advanceTimeBy(500)
        runCurrent()
        late.assertClean()
    }

    @Test
    fun `a photo that falls due while the last is on its way comes at once with a hint`() = runTest {
        photoMs = 2_300
        val alone = pressed()
        turn(12f * 2.2f)
        assertEquals("The last one has not arrived", 1, asked.size)
        turn(12f * 0.2f)
        assertEquals(2, asked.size)
        assertEquals(Hint.SLOWER, alone.panorama.state.value.advice!!.hint)
        alone.panorama.stop()
        advanceTimeBy(3_000)
        runCurrent()
        assertEquals(1, alone.panoramas.size)
        alone.assertClean()
    }

    @Test
    fun `taking waits while two photos are not joined yet`() = runTest {
        join.joinMs = 4_000
        val alone = pressed()
        turn(60f)
        assertEquals(2, asked.size)
        advanceTimeBy(10_000)
        runCurrent()
        assertTrue(mostOpen <= 2)
        alone.panorama.stop()
        advanceTimeBy(20_000)
        runCurrent()
        alone.assertClean()
    }

    /** Everything that ends a turn from outside, and what is said about it. */
    private val ends = listOf<Triple<String, Int?, suspend TestScope.(Alone) -> Unit>>(
        Triple("a second press", null) { it.panorama.stop() },
        Triple("a closing camera", null) { alone -> alone.context.cameras.value = alone.context.camera.copy(isOpen = false) },
        Triple("another lens", null) { alone -> alone.context.cameras.value = alone.context.camera.copy(lens = testLens("2")) },
        Triple("a lost camera", null) { alone -> alone.engine.state.value = EngineState.Failed(FailureReason.DISCONNECTED) },
        Triple("critical heat", R.string.panorama_interrupted) { host.heat.value = Heat.CRITICAL },
        Triple("standing still", null) { turn(0f, ms = 10_500) },
        Triple("no more motion data", R.string.panorama_interrupted) { advanceTimeBy(3_000) },
    )

    @Test
    fun `whatever ends the turn, what there is is saved once`() = runTest {
        for ((name, message, end) in ends) for (degrees in listOf(30f, 5f)) {
            host.heat.value = Heat.FINE
            asked.clear()
            join.begun.clear()
            val alone = pressed()
            turn(degrees)
            end(alone)
            turn(0f, ms = 500)
            val job = alone.context.saved.single()
            assertEquals("$name after $degrees", degrees > 20, job.isPanorama())
            if (!job.isPanorama()) {
                assertTrue("$name: the shot itself", job.source is PhotoSource.Yuv)
                assertEquals("$name: turned as usual", 90, job.rotation)
                assertTrue(job.metadata!!.takenAt > Instant.EPOCH)
            }
            assertEquals(name, listOfNotNull(message).map { CaptureMessage.Note(it) }, alone.context.messages)
            assertEquals("$name: no other photo", 0, alone.context.shots.size)
            alone.assertClean()
        }
    }

    @Test
    fun `turning back ends it`() = runTest {
        val alone = pressed()
        turn(50f)
        turn(-25f)
        turn(0f, ms = 300)
        assertEquals(1, alone.panoramas.size)
        assertEquals(1, alone.context.saved.size)
        alone.assertClean()
    }

    @Test
    fun `turning too fast ends it with the last photo that fits`() = runTest {
        val alone = pressed()
        turn(45f)
        val before = asked.size
        turn(90f, speed = 900f)
        turn(0f, ms = 1_000)
        assertEquals(1, alone.context.saved.size)
        assertEquals(1, alone.panoramas.size)
        assertEquals(before, join.begun.single().yaws.size)
        assertEquals(listOf(CaptureMessage.Note(R.string.panorama_too_fast)), alone.context.messages)
        alone.assertClean()
    }

    @Test
    fun `a photo that shares too little is not joined`() = runTest {
        startMs = 1_000
        photoMs = 1_100
        val alone = pressed()
        turn(0f, ms = 1_200)
        turn(21f)
        assertEquals(2, asked.size)
        turn(100f, speed = 100f)
        turn(0f, ms = 1_000)
        assertEquals("Only the first", 1, join.begun.single().yaws.size)
        assertFalse(alone.context.saved.single().isPanorama())
        assertEquals(listOf(CaptureMessage.Note(R.string.panorama_too_fast)), alone.context.messages)
        alone.assertClean()
    }

    @Test
    fun `a photo that does not fit ends it before that one`() = runTest {
        for ((refused, covers) in listOf(3 to 100f, 1 to 62f, 0 to 0f, 3 to 179f)) {
            asked.clear()
            join.begun.clear()
            join.refusesAt = refused
            join.covers = covers
            val alone = pressed()
            turn(100f)
            advanceTimeBy(500)
            runCurrent()
            assertEquals("$refused", refused, join.begun.single().yaws.size)
            assertEquals("$refused", refused > 1, alone.context.saved.single().isPanorama())
            val message = when {
                refused == 0 -> R.string.panorama_too_steep
                covers < 170 -> R.string.panorama_does_not_fit
                else -> null
            }
            assertEquals("$refused at $covers", listOfNotNull(message).map { CaptureMessage.Note(it) }, alone.context.messages)
            alone.assertClean()
        }
    }

    @Test
    fun `a failed photo ends it`() = runTest {
        for (at in listOf(2, 1)) {
            asked.clear()
            failsAt = at
            val alone = pressed()
            turn(100f)
            assertEquals("$at", at > 1, alone.context.saved.single().isPanorama())
            assertEquals(listOf(CaptureMessage.Note(R.string.panorama_interrupted)), alone.context.messages)
            assertEquals(at + 1, asked.size)
            alone.assertClean()
        }
    }

    @Test
    fun `a photo that never arrives ends it`() = runTest {
        val alone = pressed()
        turn(10f)
        alone.engine.exposure = CompletableDeferred()
        turn(12f)
        assertEquals(2, alone.engine.captures)
        turn(0f, ms = 8_000)
        assertEquals("The first one", 1, alone.context.saved.size)
        assertEquals(listOf(CaptureMessage.Note(R.string.panorama_interrupted)), alone.context.messages)
        alone.assertClean()
    }

    /** It says so from the end of the turn until it is over, without a break, and at no other time. */
    private fun Alone.assertSaidThatItEnds(name: String) {
        val during = states.filter { it.isRunning }
        assertFalse("$name: too early", during.first().isEnding)
        assertTrue("$name: never said", during.last().isEnding)
        assertTrue("$name: with a break", during.dropWhile { !it.isEnding }.all { it.isEnding })
        assertTrue("$name: only at the end", states.none { it.isOrdinary && !it.isEnding })
        assertFalse("$name: still said", states.last().isRunning || states.last().isEnding)
    }

    @Test
    fun `the state says that the turn is ending, whatever ends it`() = runTest {
        val more = listOf<Pair<String, suspend TestScope.(Alone) -> Unit>>(
            "completing it" to { turn(120f) },
            "turning back" to { turn(-25f) },
            "turning too fast" to { turn(90f, speed = 900f) },
            "a photo that does not fit" to { join.refusesAt = 2; turn(30f) },
            "a failed photo" to { failsAt = asked.size; turn(30f) },
            "a photo that never arrives" to { it.engine.exposure = CompletableDeferred(); turn(22f); turn(0f, ms = 8_000) },
            "too little memory" to { join.lacksMemory = { true }; turn(30f) },
        )
        for ((name, end) in ends.map { it.first to it.third } + more) {
            host.heat.value = Heat.FINE
            asked.clear()
            join.begun.clear()
            join.refusesAt = -1
            join.lacksMemory = { false }
            failsAt = -1
            val alone = pressed(showsAll = true)
            turn(30f)
            assertFalse(name, alone.states.any { it.isEnding })
            end(alone)
            turn(0f, ms = 1_000)
            alone.assertSaidThatItEnds(name)
            assertTrue("$name: there are photos", alone.states.none { it.isOrdinary })
            alone.assertClean()
        }
    }

    @Test
    fun `the state says so if the turn ends before its first photo`() = runTest {
        val steep = pressed(showsAll = true)
        move(Attitude.of(yaw, 60f, 0f))
        turn(0f, ms = 500)
        steep.assertSaidThatItEnds("too steep")

        failsAt = 0
        val failed = pressed(showsAll = true)
        turn(5f)
        failed.assertSaidThatItEnds("no first photo")

        // While focus and exposure come to rest.
        val early = Alone(this, lens, join, showsAll = true)
        early.engine.open(SessionConfig(lens.id, CaptureMode.PANORAMA, StillFormat.JPEG, null))
        val settling = CompletableDeferred<Unit>().also { early.engine.settling = it }
        early.job = backgroundScope.launch { early.panorama.run() }
        runCurrent()
        early.panorama.stop()
        assertTrue("At once", early.panorama.state.value.isEnding)
        settling.complete(Unit)
        turn(0f, ms = 500)
        early.assertSaidThatItEnds("a press at once")

        // Nothing is joined then, and it does not say so.
        for (alone in listOf(steep, early)) {
            assertEquals(1, alone.context.shots.size)
            assertTrue(alone.states.filter { it.isEnding }.all { it.isOrdinary })
        }
        assertTrue("Known once the photo has failed", failed.states.filter { it.isEnding }.all { it.isOrdinary })
    }

    private val notStarted = CaptureMessage.Note(R.string.panorama_not_started)

    @Test
    fun `without a first photo an ordinary one is tried`() = runTest {
        failsAt = 0
        val alone = pressed(showsAll = true)
        turn(5f)
        assertEquals(1, alone.context.shots.size)
        assertEquals("As it was before", null, alone.context.holds.last())
        assertEquals(0, alone.context.saved.size)
        assertEquals(listOf(notStarted), alone.context.messages)
        alone.assertClean()

        // What the ordinary photo says about its own failure is enough.
        asked.clear()
        val broken = pressed(showsAll = true)
        broken.context.onShoot = { false }
        turn(5f)
        assertEquals(1, broken.context.shots.size)
        assertEquals(emptyList<CaptureMessage>(), broken.context.messages)
        assertFalse("There is no panorama", (alone.states + broken.states).any { it.isSaving })
    }

    @Test
    fun `an ordinary photo is taken where a turn cannot begin`() = runTest {
        // The camera delivers only JPEG.
        host.turning = turning
        val alone = Alone(this, lens, join)
        alone.engine.refusesMerging = true
        alone.engine.open(SessionConfig(lens.id, CaptureMode.PANORAMA, StillFormat.JPEG, null))
        alone.job = backgroundScope.launch { alone.panorama.run() }
        runCurrent()
        assertEquals(1, alone.context.shots.size)
        assertEquals(listOf(notStarted), alone.context.messages)
        alone.assertClean()

        // Meanwhile there is nothing to stop.
        val slow = Alone(this, lens, join, showsAll = true)
        slow.engine.refusesMerging = true
        slow.engine.open(SessionConfig(lens.id, CaptureMode.PANORAMA, StillFormat.JPEG, null))
        val taken = CompletableDeferred<Unit>()
        slow.context.onShoot = { taken.await(); true }
        slow.job = backgroundScope.launch { slow.panorama.run() }
        runCurrent()
        assertTrue(slow.panorama.state.value.let { it.isEnding && it.isOrdinary })
        taken.complete(Unit)
        runCurrent()
        slow.assertClean()

        // The camera fails while focus and exposure come to rest.
        val lost = Alone(this, lens, join, showsAll = true)
        val settling = CompletableDeferred<Unit>().also { lost.engine.settling = it }
        lost.engine.open(SessionConfig(lens.id, CaptureMode.PANORAMA, StillFormat.JPEG, null))
        lost.job = backgroundScope.launch { lost.panorama.run() }
        runCurrent()
        settling.completeExceptionally(EngineException(FailureReason.DEVICE_ERROR))
        runCurrent()
        assertEquals(1, lost.context.shots.size)
        assertEquals(listOf(notStarted), lost.context.messages)
        lost.assertSaidThatItEnds("a camera that fails at once")
        assertTrue(lost.states.any { it.isOrdinary })

        // The sensors say nothing.
        val silent = pressed()
        advanceTimeBy(3_000)
        runCurrent()
        assertEquals(1, silent.context.shots.size)
        assertEquals(listOf(notStarted), silent.context.messages)
        silent.assertClean()

        // The camera does not tell its exposure and cannot hold it either.
        val unsure = Alone(this, lens.copy(canLockExposure = false), join)
        unsure.engine.open(SessionConfig(lens.id, CaptureMode.PANORAMA, StillFormat.JPEG, null))
        unsure.engine.readings.value = CameraReadings(null, null, null)
        unsure.job = backgroundScope.launch { unsure.panorama.run() }
        turn(1f)
        assertEquals(1, unsure.context.shots.size)
        assertEquals(listOf(notStarted), unsure.context.messages)
        assertEquals(0, asked.size)
        unsure.assertClean()
    }

    @Test
    fun `looking up or down too steeply gives an ordinary photo that says why`() = runTest {
        val long = lens.copy(focalLengthMm = 40f)
        for ((used, pitch) in listOf(long to -90f, long to 90f, lens to 50f, lens to -50f, lens to 44f)) {
            asked.clear()
            join.begun.clear()
            val alone = pressed(used)
            repeat(20) {
                move(Attitude.of(yaw, pitch, 0f))
                advanceTimeBy(20)
            }
            runCurrent()
            assertEquals("$pitch", pitch == 44f, alone.isRunning)
            if (pitch == 44f) {
                alone.panorama.stop()
                advanceTimeBy(500)
                runCurrent()
                assertEquals(1, alone.context.saved.size)
            } else {
                assertEquals("$pitch", 1, alone.context.shots.size)
                assertEquals("$pitch", listOf(CaptureMessage.Note(R.string.panorama_too_steep)), alone.context.messages)
            }
            alone.assertClean()
        }
    }

    @Test
    fun `pressing again at once still gives a photo`() = runTest {
        val alone = pressed()
        alone.panorama.stop()
        turn(1f)
        advanceTimeBy(500)
        runCurrent()
        assertEquals(1, alone.context.shots.size + alone.context.saved.size)
        alone.assertClean()
    }

    @Test
    fun `too little memory halves the panorama once`() = runTest {
        join.lacksMemory = { it.view.width == 4_000 && it.yaws.size == 1 }
        val alone = pressed()
        turn(60f)
        alone.panorama.stop()
        advanceTimeBy(500)
        runCurrent()
        val (full, half) = join.begun
        assertEquals(1, full.yaws.size)
        assertEquals(LensView(1_250f, 2_000, 1_500), half.view)
        assertEquals("The first one is there again", asked.size, half.yaws.size)
        assertTrue("It is said once it is saved", (alone.context.saved.single().source as PhotoSource.Made).isReduced)
        assertTrue(alone.context.saved.single().isPanorama())
        assertEquals(emptyList<CaptureMessage>(), alone.context.messages)
        alone.assertClean()
    }

    @Test
    fun `too little memory for the half gives the first photo with a message`() = runTest {
        for (at in 0..1) {
            asked.clear()
            join.begun.clear()
            join.lacksMemory = { it.yaws.size == at }
            val alone = pressed()
            turn(60f)
            assertEquals("$at", 2, join.begun.size)
            assertFalse(alone.context.saved.single().isPanorama())
            assertTrue(alone.context.saved.single().source is PhotoSource.Yuv)
            assertEquals(listOf(CaptureMessage.Note(R.string.panorama_no_memory)), alone.context.messages)
            alone.assertClean()
        }
    }

    @Test
    fun `the same half size is not tried twice`() = runTest {
        join.lacksMemory = { it.yaws.size == if (it.view.width == 4_000) 0 else 1 }
        val alone = pressed()
        turn(60f)
        assertEquals(2, join.begun.size)
        assertFalse(alone.context.saved.single().isPanorama())
        assertEquals(listOf(CaptureMessage.Note(R.string.panorama_no_memory)), alone.context.messages)
        alone.assertClean()
    }

    @Test
    fun `too little memory later keeps what has been joined`() = runTest {
        join.lacksMemory = { it.yaws.size == 3 }
        val alone = pressed()
        turn(100f)
        assertEquals(3, join.begun.single().yaws.size)
        assertTrue(alone.context.saved.single().isPanorama())
        assertFalse("It has its full size", (alone.context.saved.single().source as PhotoSource.Made).isReduced)
        assertEquals(listOf(CaptureMessage.Note(R.string.panorama_interrupted)), alone.context.messages)
        alone.assertClean()
    }

    // With the rest of the screen.

    private val saver = FakeSaver()
    private val settings = FakeSettings()

    private fun TestScope.screen(
        engine: FakeCameraEngine = engineFor(),
        hasGyroscope: Boolean = true,
        forOtherApp: Boolean = false,
        saver: PhotoSaver = this@PanoramaControllerTest.saver,
    ): CaptureViewModel {
        host.turning = turning.takeIf { hasGyroscope }
        val viewModel = CaptureViewModel(
            engine, saver, FakeVideoSaver(), settings, FakeLocation(), { true }, FakeEncoder, host, shotJoin = join,
        )
        backgroundScope.launch { viewModel.state.collect {} }
        if (forOtherApp) viewModel.useOnly(CaptureMode.PANORAMA) else viewModel.startIn(CaptureMode.PANORAMA)
        viewModel.onStart()
        runCurrent()
        return viewModel
    }

    @Test
    fun `it is offered only where it works, and Photo is used otherwise`() = runTest {
        fun check(isOffered: Boolean, viewModel: CaptureViewModel, engine: FakeCameraEngine) {
            val state = viewModel.state.value
            assertEquals(isOffered, state.panorama.isOffered)
            val mode = if (isOffered) CaptureMode.PANORAMA else CaptureMode.PHOTO
            assertEquals(mode, state.mode)
            assertEquals(mode, engine.config!!.mode)
        }

        val good = engineFor()
        check(true, screen(good), good)
        val still = engineFor()
        check(false, screen(still, hasGyroscope = false), still)
        val fixed = engineFor(lens.copy(canLockWhiteBalance = false))
        check(false, screen(fixed), fixed)
        val lent = engineFor()
        check(false, screen(lent, forOtherApp = true), lent)
    }

    @Test
    fun `it is offered while another mode is in use`() = runTest {
        val viewModel = screen()
        viewModel.onMode(CaptureMode.PHOTO)
        runCurrent()
        assertTrue(viewModel.state.value.panorama.isOffered)
    }

    @Test
    fun `the user's own values come back untouched and are never shown changed`() = runTest {
        val engine = engineFor()
        val viewModel = screen(engine)
        viewModel.onMode(CaptureMode.PRO)
        runCurrent()
        val own = ManualControls(ManualExposure(800, 10_000_000), 2f, WhiteBalance.Temperature(4_000))
        viewModel.context.setControls { copy(manual = own) }
        viewModel.onZoom(3f)
        viewModel.onFlash(FlashMode.TORCH)
        viewModel.onMode(CaptureMode.PANORAMA)
        runCurrent()
        assertEquals("No zoom, no light", CaptureControls(), engine.controls)
        for (fails in listOf(false, true)) {
            asked.clear()
            failsAt = if (fails) 1 else -1
            viewModel.onShutter()
            turn(30f)
            assertEquals(own, viewModel.state.value.controls.manual)
            if (!fails) viewModel.onShutter()
            turn(0f, ms = 500)
            assertTrue(asked.all { it.controls.manual.whiteBalance == WhiteBalance.Locked && it.controls.flash == FlashMode.OFF })
            assertFalse(viewModel.state.value.isOccupied)
            assertEquals(ManualControls(), engine.controls.manual)
        }
        viewModel.onMode(CaptureMode.PHOTO)
        runCurrent()
        assertEquals(ManualControls(), engine.controls.manual)
        viewModel.onMode(CaptureMode.PRO)
        runCurrent()
        assertEquals(own, engine.controls.manual)
        assertEquals(3f, engine.controls.zoom)
    }

    @Test
    fun `a second press saves one panorama`() = runTest {
        settings.settings.value = AppSettings(privacy = PrivacyLevel.STANDARD)
        val viewModel = screen()
        viewModel.onShutter()
        turn(50f)
        assertTrue(viewModel.state.value.shutterEnabled)
        // The fourth photo is still being joined.
        join.joinMs = 300
        turn(14f)
        viewModel.onShutter()
        runCurrent()
        assertTrue(viewModel.state.value.isOccupied && viewModel.state.value.panorama.isEnding)
        assertFalse("There is nothing more to stop", viewModel.state.value.shutterEnabled)
        val photos = asked.size
        viewModel.onShutter()
        turn(0f, ms = 1_000)
        assertEquals("A third press does nothing", photos, asked.size)
        assertTrue(saver.jobs.single().isPanorama())
        assertEquals(1, viewModel.state.value.shots.size)
        assertFalse(viewModel.state.value.isOccupied)
        assertTrue(viewModel.state.value.shutterEnabled)
    }

    @Test
    fun `the shutter waits until the panorama is saved or lost`() = runTest {
        for (isLost in listOf(false, true)) {
            val saving = CompletableDeferred<Unit>()
            val encoder = object : ImageEncoder by FakeEncoder {
                override suspend fun encode(job: PhotoJob): EncodedPhoto {
                    saving.await()
                    if (isLost) throw OutOfMemoryError("test")
                    return EncodedPhoto(ByteArray(0))
                }
            }
            val noRaw = object : DngWriter {
                override suspend fun write(raw: RawSource, rotation: Int, privacy: PrivacyLevel, metadata: PhotoMetadata?) = error("No RAW")
            }
            val real = QueuedPhotoSaver(backgroundScope, encoder, FakeStorage, FileNamer(Clock.systemUTC()), noRaw)
            val engine = engineFor()
            val viewModel = screen(engine, saver = real)
            viewModel.onShutter()
            turn(50f)
            viewModel.onShutter()
            turn(0f, ms = 1_000)
            assertFalse("The turn is over", viewModel.state.value.isOccupied)
            assertTrue("It says why", viewModel.state.value.panorama.isSaving)
            assertFalse(viewModel.state.value.shutterEnabled)
            val photos = asked.size
            viewModel.onShutter()
            turn(0f, ms = 500)
            assertEquals("It waits", photos, asked.size)

            // Somebody leaves and comes back meanwhile.
            viewModel.onStop()
            runCurrent()
            viewModel.onStart()
            runCurrent()
            assertEquals(EngineState.Previewing, engine.state.value)
            assertFalse(viewModel.state.value.shutterEnabled)
            assertTrue(viewModel.state.value.panorama.isSaving)
            saving.complete(Unit)
            runCurrent()
            assertTrue(viewModel.state.value.shutterEnabled)
            assertFalse(viewModel.state.value.panorama.isSaving)
            assertEquals(if (isLost) 0 else 1, viewModel.state.value.shots.size)
            viewModel.onShutter()
            turn(5f)
            assertTrue(asked.size > photos)
            viewModel.onStop()
            turn(0f, ms = 1_000)
        }
    }

    @Test
    fun `leaving saves what there is before the camera closes`() = runTest {
        for (isGone in listOf(false, true)) {
            saver.jobs.clear()
            join.begun.clear()
            val engine = engineFor()
            val viewModel = screen(engine)
            viewModel.onShutter()
            turn(50f)
            viewModel.onStop()
            if (isGone) viewModel.viewModelScope.cancel()
            turn(0f, ms = 500)
            assertTrue(saver.jobs.single().isPanorama())
            assertEquals(join.begun.single().yaws.size, 3)
            assertEquals(EngineState.Closed, engine.state.value)
            saver.jobs.single().source!!.close()
            assertEquals(0, open)
        }
    }

    @Test
    fun `a turn that ends late leaves the next screen's controls alone`() = runTest {
        photoMs = 600
        val engine = engineFor()
        val old = screen(engine)
        old.onShutter()
        turn(22f)
        assertEquals("One is on its way", 2, asked.size)
        // Android starts the new screen before it stops the old one.
        val next = CaptureViewModel(
            engine, FakeSaver(), FakeVideoSaver(), settings, FakeLocation(), { true }, FakeEncoder, host, shotJoin = FakeJoin(),
        )
        next.startIn(CaptureMode.PRO)
        next.onStart()
        runCurrent()
        assertEquals("Not those of the turn", ManualControls(), engine.controls.manual)
        val own = ManualControls(ManualExposure(800, 10_000_000), 2f)
        next.context.setControls { copy(zoom = 3f, manual = own) }
        old.onStop()
        turn(0f, ms = 1_500)
        assertFalse(old.panorama.isRunning)
        assertEquals(1, saver.jobs.size)
        assertEquals(CaptureControls(zoom = 3f, manual = own), engine.controls)
        assertEquals(EngineState.Previewing, engine.state.value)

        // And back again, where nothing of the turn may be left.
        old.onStart()
        next.onStop()
        turn(0f, ms = 100)
        assertEquals(CaptureControls(), engine.controls)
        next.onStart()
        turn(0f, ms = 100)
        assertEquals(CaptureControls(zoom = 3f, manual = own), engine.controls)
    }

    @Test
    fun `restarting the camera ends the turn`() = runTest {
        val engine = engineFor()
        val viewModel = screen(engine)
        viewModel.onShutter()
        turn(50f)
        viewModel.onRetry()
        turn(0f, ms = 500)
        assertTrue(saver.jobs.single().isPanorama())
        assertEquals(EngineState.Previewing, engine.state.value)
        assertEquals(ManualControls(), engine.controls.manual)
        assertFalse(viewModel.state.value.isOccupied)
    }

    @Test
    fun `nothing can be changed meanwhile`() = runTest {
        val engine = engineFor()
        val viewModel = screen(engine)
        viewModel.onShutter()
        turn(25f)
        val config = engine.config
        val controls = engine.controls
        val before = settings.settings.value
        assertTrue(viewModel.state.value.isOccupied)
        viewModel.onMode(CaptureMode.VIDEO)
        viewModel.onFlipCamera()
        viewModel.onLens(LensChoice(testLens("2"), 1f, "2"))
        viewModel.onExposure(5)
        viewModel.onFlash(FlashMode.ON)
        viewModel.onTimer(10)
        viewModel.onPrivacy(PrivacyLevel.STANDARD)
        turn(10f)
        assertEquals(before, settings.settings.value)
        assertTrue(config === engine.config)
        assertEquals(controls, engine.controls)
        // Changed elsewhere, it waits until the turn is over.
        settings.settings.value = before.copy(format = StillFormat.PNG)
        turn(10f)
        assertTrue(config === engine.config && viewModel.state.value.panorama.isRunning)
        viewModel.onShutter()
        turn(0f, ms = 500)
        assertEquals(StillFormat.PNG, engine.config!!.format)
        assertEquals(1, saver.jobs.size)
    }

    @Test
    fun `the timer starts it, and nothing is taken if it is cancelled`() = runTest {
        settings.settings.value = AppSettings(timerSeconds = 3)
        val engine = engineFor()
        val viewModel = screen(engine)
        viewModel.onShutter()
        turn(0f, ms = 1_500)
        assertEquals(2, viewModel.state.value.countdown)
        viewModel.onShutter()
        turn(0f, ms = 5_000)
        assertEquals(0, asked.size + saver.jobs.size)
        assertFalse(viewModel.state.value.isOccupied)

        viewModel.onShutter()
        turn(0f, ms = 3_100)
        assertTrue(viewModel.state.value.panorama.isRunning)
        turn(30f)
        viewModel.onShutter()
        turn(0f, ms = 500)
        assertTrue(saver.jobs.single().isPanorama())
    }

    @Test
    fun `volume keys and headset button start and end it`() = runTest {
        settings.settings.value = AppSettings(headsetShutter = true)
        for (key in listOf(KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.KEYCODE_HEADSETHOOK)) {
            saver.jobs.clear()
            val viewModel = screen()
            val keys = HardwareKeys(backgroundScope)
            fun press() {
                for (isDown in listOf(true, false)) keys.onKey(key, isDown, false, viewModel.state.value, viewModel)
                turn(0f, ms = 400)
            }
            press()
            assertTrue(viewModel.state.value.panorama.isRunning)
            turn(30f)
            press()
            turn(0f, ms = 400)
            assertTrue(saver.jobs.single().isPanorama())
            viewModel.onStop()
            runCurrent()
        }
    }

    // With the real panorama behind it.

    /** Counts the photos that are being joined, which happens outside the time of the test. */
    private class Watched(private val real: ShotJoin) : ShotJoin {
        val busy = AtomicInteger()
        var newest: Joining? = null

        override fun begin(view: LensView): Joining = real.begin(view).let { joining ->
            newest = joining
            object : Joining by joining {
                override suspend fun add(frame: CapturedFrame, attitude: Attitude): Boolean {
                    busy.incrementAndGet()
                    try {
                        return joining.add(frame, attitude)
                    } finally {
                        busy.decrementAndGet()
                    }
                }
            }
        }
    }

    /** Turns by 100 degrees through drawn surroundings and returns the rows of the panorama. */
    private suspend fun TestScope.joined(shotJoin: ShotJoin, side: Int): List<IntArray> {
        // 800 pixels of focal length, as the lens has with photos of this size.
        val turns = Turns(width = 1_280, height = 720, viewDegrees = 77.32)
        picture = { turns.shot(it.leaned(90f)) }
        yaw = -50f * side
        val watched = Watched(shotJoin)
        val alone = pressed(lens.copy(yuvSizes = listOf(PixelSize(1_280, 720))), watched)
        repeat(110) {
            turn(1f * side, speed = 12f)
            while (watched.busy.get() > 0) {
                Thread.sleep(5)
                runCurrent()
            }
        }
        // It has gone 110 degrees, and ends by hand.
        alone.panorama.stop()
        repeat(200) {
            advanceTimeBy(10)
            Thread.sleep(5)
            runCurrent()
        }
        val job = alone.context.saved.single()
        assertTrue(job.isPanorama())
        assertEquals(emptyList<CaptureMessage>(), alone.context.messages)
        val source = job.source as PhotoSource.Made
        assertTrue("The next turn waits until it is saved", source.takesAllRoom)
        assertTrue(watched.newest!!.degrees > 100)
        val rows = runBlocking { source.make() }
        assertEquals("Only the rows still hold the panorama", 0f, watched.newest!!.degrees)
        val drawn = List(rows.height) { y -> IntArray(rows.width).also { rows.row(y, it) } }
        job.source!!.close()
        assertEquals("Frames left open", 0, open)
        return drawn
    }

    /** The level line of the drawing stays on one row, over [least] degrees at [focal] pixels to the radian. */
    private fun assertLevel(rows: List<IntArray>, focal: Double, least: Double) {
        fun light(x: Int, y: Int) = rows[y][x] shr 8 and 0xFF
        val width = rows[0].size
        assertTrue("Only $width wide", width >= Math.toRadians(least) * focal)
        assertTrue("Wider than high", width > rows.size)
        // The line is a degree high, so its middle counts.
        val at = (0 until width).map { x ->
            val brightest = rows.indices.maxBy { y -> light(x, y) }
            (brightest - 20..brightest + 20).filter { light(x, it) > light(x, brightest) - 20 }.average()
        }.sorted()
        val middle = at[width / 2]
        val straight = at.count { abs(it - middle) <= 3 }
        assertTrue("The line leaves its row: $straight of $width, from ${at.first()} to ${at.last()}", straight >= width * 0.95)
        assertTrue("In the middle", abs(middle - rows.size / 2) < rows.size / 10)
    }

    @Test
    fun `drawn photos of a turn become one level panorama`() = runTest(timeout = 3.minutes) {
        for (side in listOf(1, -1)) assertLevel(joined(JoinedShots(), side), focal = 800.0, least = 135.0)
    }

    @Test
    fun `drawn photos are joined at half the size if memory is short`() = runTest(timeout = 3.minutes) {
        val real = JoinedShots()
        val short = object : ShotJoin {
            override fun begin(view: LensView): Joining = real.begin(view).let { joining ->
                if (view.width < 1_280) return joining
                object : Joining by joining {
                    private var added = 0

                    override suspend fun add(frame: CapturedFrame, attitude: Attitude): Boolean {
                        if (added++ == 1) throw OutOfMemoryError("test")
                        return joining.add(frame, attitude)
                    }
                }
            }
        }
        assertLevel(joined(short, 1), focal = 400.0, least = 135.0)
    }
}
