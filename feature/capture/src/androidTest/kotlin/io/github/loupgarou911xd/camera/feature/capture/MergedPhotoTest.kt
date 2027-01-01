// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.feature.capture

import android.Manifest
import android.content.Context
import android.graphics.BitmapFactory
import android.graphics.ImageFormat
import android.media.Image
import android.media.ImageReader
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.rule.GrantPermissionRule
import io.github.loupgarou911xd.camera.core.camera.CameraEngine
import io.github.loupgarou911xd.camera.core.camera.CameraReadings
import io.github.loupgarou911xd.camera.core.camera.CapturedFrame
import io.github.loupgarou911xd.camera.core.camera.EngineState
import io.github.loupgarou911xd.camera.core.camera.PreviewTarget
import io.github.loupgarou911xd.camera.core.camera.QuirkRegistry
import io.github.loupgarou911xd.camera.core.camera.camera2.Camera2Engine
import io.github.loupgarou911xd.camera.core.media.AndroidDngWriter
import io.github.loupgarou911xd.camera.core.media.AndroidImageEncoder
import io.github.loupgarou911xd.camera.core.media.CacheStorage
import io.github.loupgarou911xd.camera.core.media.FileNamer
import io.github.loupgarou911xd.camera.core.media.PendingVideoSaver
import io.github.loupgarou911xd.camera.core.media.QueuedPhotoSaver
import io.github.loupgarou911xd.camera.core.settings.AppSettings
import io.github.loupgarou911xd.camera.core.settings.SettingsRepository
import java.io.File
import java.nio.ByteBuffer
import java.time.Clock
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Night and HDR photos with the real camera, merging and files. Only the light is made up, because the emulator's
 * camera always reports the same: how much of it there is, and the content of live frames when they arrive.
 */
@RunWith(AndroidJUnit4::class)
class MergedPhotoTest {
    @get:Rule
    val permission: GrantPermissionRule = GrantPermissionRule.grant(Manifest.permission.CAMERA)

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val folder = File(context.cacheDir, "merged-${UUID.randomUUID()}")
    private val scope = CoroutineScope(Dispatchers.Default)
    private val readers = mutableListOf<ImageReader>()
    private val real = Camera2Engine(context, QuirkRegistry.Default)
    private val light = MutableStateFlow<CameraReadings?>(BRIGHT)
    private val engine = object : CameraEngine by real {
        override val readings = light

        override suspend fun settle(): CameraReadings? {
            real.settle()
            return light.value
        }

        /** What the app set, and what the camera calls instead. */
        private var analyzers: Pair<(Image) -> Unit, (Image) -> Unit>? = null

        override fun setAnalyzer(analyzer: (Image) -> Unit) {
            val own: (Image) -> Unit = { image ->
                received.incrementAndGet()
                val white = whitePercent
                if (white == null) analyzer(image) else viewModel?.context?.liveFrames?.offer { halves(white) }
            }
            analyzers = analyzer to own
            real.setAnalyzer(own)
        }

        override fun removeAnalyzer(analyzer: (Image) -> Unit) {
            analyzers?.takeIf { it.first === analyzer }?.let { real.removeAnalyzer(it.second) }
        }
    }
    private val received = AtomicInteger()

    /** The share of white in black, 0 for grey, or null for what the camera shows. */
    @Volatile
    private var whitePercent: Int? = 0

    private fun halves(white: Int) = LumaFrame(
        10, 10, 10, ByteBuffer.wrap(ByteArray(100) { if (white == 0) 120 else if (it < white) -1 else 5 }),
    )
    private val settings = object : SettingsRepository {
        override val settings = MutableStateFlow(AppSettings())
        override suspend fun update(change: (AppSettings) -> AppSettings) = settings.update(change)
    }
    private val merged = AtomicInteger()
    private val majorities = CopyOnWriteArrayList<Boolean>()
    private var viewModel: CaptureViewModel? = null

    /** Merges as usual and counts the shots. */
    private val merge = object : ShotMerge {
        private val real = MergedShots()
        override val shotTime = real.shotTime

        override fun begin(majority: Boolean): ShotStack {
            majorities += majority
            val stack = real.begin(majority)
            return object : ShotStack by stack {
                override suspend fun add(frame: CapturedFrame) {
                    stack.add(frame)
                    merged.incrementAndGet()
                }
            }
        }
    }

    @Before
    fun setUp() = runBlocking {
        scope.launch {
            real.previewSize.filterNotNull().collect { size ->
                val reader = ImageReader.newInstance(size.width, size.height, ImageFormat.PRIVATE, 3)
                reader.setOnImageAvailableListener({ it.acquireLatestImage()?.close() }, Handler(Looper.getMainLooper()))
                synchronized(readers) { readers += reader }
                real.attachPreview(PreviewTarget(reader.surface, size))
            }
        }
        val lens = withTimeout(10_000) { real.lenses.first { it.isNotEmpty() } }.first()
        assumeTrue("Cannot merge", lens.canMerge)
        val storage = CacheStorage(folder)
        val namer = FileNamer(Clock.systemDefaultZone())
        val encoder = AndroidImageEncoder(context)
        val nowhere = object : LocationSource {
            override suspend fun current() = null
        }
        withContext(Dispatchers.Main) {
            viewModel = CaptureViewModel(
                engine, QueuedPhotoSaver(scope, encoder, storage, namer, AndroidDngWriter()),
                PendingVideoSaver(scope, storage, namer, { Long.MAX_VALUE }), settings, nowhere, { false }, encoder,
                AndroidSeriesHost(context), merge,
            ).also { it.onStart() }
        }
        scope.launch { viewModel!!.state.collect {} }
        ready(forMerging = false)
    }

    @After
    fun tearDown() {
        runBlocking {
            withContext(Dispatchers.Main) {
                viewModel?.onStop()
                viewModel?.viewModelScope?.cancel()
            }
            real.close()
        }
        real.release()
        scope.cancel()
        readers.forEach { it.close() }
        folder.deleteRecursively()
    }

    private val state get() = viewModel!!.state.value

    private suspend fun until(what: String, timeoutMs: Long = 15_000, condition: () -> Boolean) {
        val end = SystemClock.elapsedRealtime() + timeoutMs
        while (!condition()) {
            assertTrue("$what did not happen: $state", SystemClock.elapsedRealtime() < end)
            delay(10)
        }
    }

    private suspend fun ready(forMerging: Boolean) = until("Ready, for merging: $forMerging") {
        state.shutterEnabled && !state.merge.isRunning && real.state.value == EngineState.Previewing &&
            real.uncompressed.value == forMerging && state.merge.isActive == forMerging
    }

    private suspend fun press() = withContext(Dispatchers.Main) { viewModel!!.onShutter() }

    private fun photos() = folder.listFiles().orEmpty().filter { file ->
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        bounds.outWidth > 0
    }

    @Test
    fun theMoonFollowsTheLightAndThePhotoIsMerged() = runBlocking {
        assertFalse(state.merge.isActive)
        light.value = DARK
        ready(forMerging = true)
        press()
        until("The series") { state.merge.isRunning }
        until("Its end") { !state.merge.isRunning }
        val end = SystemClock.elapsedRealtime()
        until("The photo", 30_000) { photos().size == 1 }
        Log.i("MergedPhoto", "${merged.get()} shots, saved ${SystemClock.elapsedRealtime() - end} ms after the last")
        assertTrue("${merged.get()} shots", merged.get() >= 6)
        assertNull(state.message)
        light.value = BRIGHT
        ready(forMerging = false)
    }

    @Test
    fun twoPhotosRightAfterEachOtherAreBothSaved() = runBlocking {
        light.value = DARK
        ready(forMerging = true)
        repeat(2) { taken ->
            ready(forMerging = true)
            press()
            until("Series $taken") { state.merge.isRunning }
            until("Its end") { !state.merge.isRunning }
        }
        until("Both photos", 60_000) { photos().size == 2 }
        assertNull(state.message)
        assertEquals(2, photos().size)
    }

    @Test
    fun theLightGoesOffDuringTheSelfTimer() = runBlocking {
        settings.update { it.copy(timerSeconds = 3) }
        // At each of these moments, the camera restarts at another point of the countdown or right at its end.
        for ((round, moment) in listOf(300L, 1_700L, 1_900L).withIndex()) {
            ready(forMerging = false)
            merged.set(0)
            press()
            until("The countdown") { state.countdown != null }
            delay(moment)
            light.value = DARK
            until("Photo $round after $moment ms", 30_000) { photos().size == round + 1 }
            assertNull("$moment ms", state.message)
            assertTrue("$moment ms: ${merged.get()} shots", merged.get() >= 6)
            light.value = BRIGHT
        }
    }

    @Test
    fun lyingStillMostShotsDecideAndTheTimeIsKnown() = runBlocking {
        light.value = AS_MANY
        ready(forMerging = true)
        assertNull("0.4 s in the hand", state.merge.seconds)
        val still = scope.launch(Dispatchers.Main) {
            while (true) {
                viewModel!!.merge.onGyroscope(0.001f, 0f, 0f, SystemClock.elapsedRealtimeNanos())
                delay(20)
            }
        }
        val plan = NightPlanner.plan(AS_MANY, isStill = true, state.lens!!)!!
        val expected = (plan.shots * plan.exposure.shutterNs / 1e9).roundToInt()
        assertTrue("$expected s", expected > 0)
        until("The time") { state.merge.seconds == expected }
        val end = takeOne()
        still.cancel()
        until("The photo", 30_000) { photos().size == 1 }
        Log.i("MergedPhoto", "lying still: ${merged.get()} shots, ${merge.shotTime.value} each, saved ${SystemClock.elapsedRealtime() - end} ms after the last")
        assertEquals(listOf(true), majorities)
        assertEquals(plan.shots, merged.get())
        assertNull(state.message)
    }

    private suspend fun next(kind: MergeKind?) = until("Next: $kind") { state.merge.next == kind }

    private suspend fun takeOne(): Long {
        press()
        until("The shots") { state.merge.isRunning }
        until("Their end") { !state.merge.isRunning }
        return SystemClock.elapsedRealtime()
    }

    @Test
    fun strongContrastGivesAnHdrPhoto() = runBlocking {
        assertTrue("No live frames next to photos", real.liveFrames.value)
        whitePercent = 8
        ready(forMerging = true)
        next(MergeKind.HDR)
        val end = takeOne()
        until("The photo", 30_000) { photos().size == 1 }
        val hdr = SystemClock.elapsedRealtime() - end
        assertEquals(6, merged.get())
        assertNull(state.message)

        // Darkness makes it a night photo of as many shots. The camera stays as it is.
        light.value = AS_MANY
        next(MergeKind.NIGHT)
        merged.set(0)
        val nightEnd = takeOne()
        until("The night photo", 30_000) { photos().size == 2 }
        Log.i("MergedPhoto", "saved after the last shot: HDR $hdr ms, night ${SystemClock.elapsedRealtime() - nightEnd} ms with ${merged.get()} shots")
        assertNull(state.message)

        light.value = BRIGHT
        next(MergeKind.HDR)
        whitePercent = 0
        ready(forMerging = false)
    }

    @Test
    fun hdrAndNightRightAfterEachOtherAreBothSaved() = runBlocking {
        whitePercent = 20
        ready(forMerging = true)
        takeOne()
        light.value = DARK
        next(MergeKind.NIGHT)
        ready(forMerging = true)
        takeOne()
        until("Both photos", 60_000) { photos().size == 2 }
        assertNull(state.message)
    }

    @Test
    fun strongContrastBeginsDuringTheSelfTimer() = runBlocking {
        settings.update { it.copy(timerSeconds = 3) }
        // The camera restarts in the middle of the countdown or close to its end.
        for ((round, moment) in listOf(200L, 1_500L).withIndex()) {
            ready(forMerging = false)
            // After a change, the next one waits.
            delay(5_500)
            merged.set(0)
            press()
            until("The countdown") { state.countdown != null }
            delay(moment)
            whitePercent = 8
            until("Photo $round after $moment ms", 30_000) { photos().size == round + 1 }
            assertNull("$moment ms", state.message)
            // Contrast must last a second first. Close to the end, both kinds are right, but nothing in between.
            val expected = if (moment < 1_000) setOf(6) else setOf(0, 6)
            assertTrue("$moment ms: ${merged.get()} shots", merged.get() in expected)
            whitePercent = 0
        }
    }

    @Test
    fun theHistogramWorksWhileContrastIsWatched() = runBlocking {
        whitePercent = null
        settings.update { it.copy(histogram = true) }
        until("The histogram") { state.aids.histogram != null }
        settings.update { it.copy(histogram = false) }
        until("Its end") { state.aids.histogram == null }
        whitePercent = 8
        ready(forMerging = true)
        val before = received.get()
        settings.update { it.copy(histogram = true) }
        until("The histogram next to HDR") { state.aids.histogram != null }
        assertFalse(state.aids.unavailable)
        assertTrue("Real frames came", received.get() > before)
        assertEquals(MergeKind.HDR, state.merge.next)
    }

    private companion object {
        val BRIGHT = CameraReadings(iso = 100, shutterNs = 5_000_000, focusDioptres = null)
        /** Just dark enough for a night photo, which then has 6 shots. */
        val AS_MANY = CameraReadings(iso = 1_600, shutterNs = 33_000_000, focusDioptres = null)
        val DARK = CameraReadings(iso = 1_600, shutterNs = 62_500_000, focusDioptres = null)
    }
}
