// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.feature.capture

import android.Manifest
import android.content.Context
import android.graphics.BitmapFactory
import android.graphics.ImageFormat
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
import java.time.Clock
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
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
 * Night photos with the real camera, merging and files. Only the darkness is made up, because the emulator's
 * camera always reports bright light.
 */
@RunWith(AndroidJUnit4::class)
class NightModeTest {
    @get:Rule
    val permission: GrantPermissionRule = GrantPermissionRule.grant(Manifest.permission.CAMERA)

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val folder = File(context.cacheDir, "night-mode-${UUID.randomUUID()}")
    private val scope = CoroutineScope(Dispatchers.Default)
    private val readers = mutableListOf<ImageReader>()
    private val real = Camera2Engine(context, QuirkRegistry.Default)
    private val light = MutableStateFlow<CameraReadings?>(BRIGHT)
    private val engine = object : CameraEngine by real {
        override val readings = light
    }
    private val settings = object : SettingsRepository {
        override val settings = MutableStateFlow(AppSettings())
        override suspend fun update(change: (AppSettings) -> AppSettings) = settings.update(change)
    }
    private val merged = AtomicInteger()
    private var viewModel: CaptureViewModel? = null

    /** Merges as usual and counts the shots. */
    private val merge = object : ShotMerge {
        override fun begin(): ShotStack {
            val stack = MergedShots().begin()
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
        state.shutterEnabled && !state.night.isRunning && real.state.value == EngineState.Previewing &&
            real.uncompressed.value == forMerging && state.night.isActive == forMerging
    }

    private suspend fun press() = withContext(Dispatchers.Main) { viewModel!!.onShutter() }

    private fun photos() = folder.listFiles().orEmpty().filter { file ->
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        bounds.outWidth > 0
    }

    @Test
    fun theMoonFollowsTheLightAndThePhotoIsMerged() = runBlocking {
        assertFalse(state.night.isActive)
        light.value = DARK
        ready(forMerging = true)
        press()
        until("The series") { state.night.isRunning }
        until("Its end") { !state.night.isRunning }
        val end = SystemClock.elapsedRealtime()
        until("The photo", 30_000) { photos().size == 1 }
        Log.i("NightMode", "${merged.get()} shots, saved ${SystemClock.elapsedRealtime() - end} ms after the last")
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
            until("Series $taken") { state.night.isRunning }
            until("Its end") { !state.night.isRunning }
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

    private companion object {
        val BRIGHT = CameraReadings(iso = 100, shutterNs = 5_000_000, focusDioptres = null)
        val DARK = CameraReadings(iso = 1_600, shutterNs = 62_500_000, focusDioptres = null)
    }
}
