// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.feature.capture

import android.Manifest
import android.content.Context
import android.graphics.BitmapFactory
import android.graphics.ImageFormat
import android.media.ImageReader
import android.os.Debug
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.loupgarou911xd.camera.core.camera.CaptureMode
import io.github.loupgarou911xd.camera.core.camera.EngineState
import io.github.loupgarou911xd.camera.core.camera.LensCapabilities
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
import io.github.loupgarou911xd.camera.core.settings.PixelSize
import io.github.loupgarou911xd.camera.core.settings.SeriesKind
import io.github.loupgarou911xd.camera.core.settings.SettingsRepository
import java.io.File
import java.time.Clock
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** A whole series with the real camera, from the shutter to the file. */
@RunWith(AndroidJUnit4::class)
class StarTrailsOnCameraTest {
    private class MemorySettings(initial: AppSettings) : SettingsRepository {
        private val current = MutableStateFlow(initial)
        override val settings: Flow<AppSettings> = current

        override suspend fun update(change: (AppSettings) -> AppSettings) = current.update(change)
    }

    private class Host(override val folder: File) : SeriesHost {
        override val batteryPercent = 100
        override val isCharging = true
        override val freeBytes = Long.MAX_VALUE
        override val heat = MutableStateFlow(Heat.FINE)
        override val heatNow = Heat.FINE
    }

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val scope = CoroutineScope(Dispatchers.Default)
    private val folder = File(context.cacheDir, "trails-${UUID.randomUUID()}")
    private val photos = File(folder, "photos")
    private val copies = File(folder, "copies")
    private val readers = mutableListOf<ImageReader>()
    private val screen = ViewModelStore()
    private lateinit var engine: Camera2Engine
    private lateinit var viewModel: CaptureViewModel

    @Before
    fun setUp() {
        InstrumentationRegistry.getInstrumentation().uiAutomation
            .grantRuntimePermission(context.packageName, Manifest.permission.CAMERA)
        engine = Camera2Engine(context, QuirkRegistry.Default)
        val encoder = AndroidImageEncoder(context)
        val storage = CacheStorage(photos)
        val namer = FileNamer(Clock.systemDefaultZone())
        viewModel = CaptureViewModel(
            engine,
            QueuedPhotoSaver(scope, encoder, storage, namer, AndroidDngWriter()),
            PendingVideoSaver(scope, storage, namer, freeBytes = { Long.MAX_VALUE }),
            MemorySettings(AppSettings(series = SeriesKind.STAR_TRAILS, trailMinutes = 0)),
            object : LocationSource {
                override suspend fun current() = null
            },
            { false },
            encoder,
            Host(copies),
        )
        screen.put("camera", viewModel)
        scope.launch { engine.previewSize.collect { size -> if (size != null) attach(size.width, size.height) } }
        scope.launch { viewModel.state.collect {} }
    }

    private fun attach(width: Int, height: Int) {
        val reader = ImageReader.newInstance(width, height, ImageFormat.PRIVATE, 3)
        reader.setOnImageAvailableListener({ it.acquireLatestImage()?.close() }, Handler(Looper.getMainLooper()))
        readers += reader
        engine.attachPreview(PreviewTarget(reader.surface, PixelSize(width, height)))
    }

    @After
    fun tearDown() {
        runBlocking {
            withContext(Dispatchers.Main) { viewModel.onStop() }
            engine.close()
        }
        InstrumentationRegistry.getInstrumentation().runOnMainSync { screen.clear() }
        engine.release()
        scope.cancel()
        readers.forEach { it.close() }
        folder.deleteRecursively()
    }

    private suspend fun waitFor(ms: Long, condition: (CaptureUiState) -> Boolean): CaptureUiState =
        withTimeout(ms) { viewModel.state.first(condition) }

    /** With null, the shots keep the length they start with. */
    private suspend fun start(shutterNs: Long?) {
        withContext(Dispatchers.Main) {
            viewModel.startIn(CaptureMode.PRO)
            viewModel.onStart()
        }
        val canDoIt = { lens: LensCapabilities -> SeriesKind.STAR_TRAILS in seriesKinds(lens) }
        assumeTrue("No lens for star trails", engine.lenses.first { it.isNotEmpty() }.any(canDoIt))
        val opened = waitFor(15_000) { it.shutterEnabled }
        // On the emulator, only the front camera allows exposures of several seconds.
        if (!canDoIt(opened.lens!!)) withContext(Dispatchers.Main) { viewModel.onFlipCamera() }
        waitFor(15_000) { it.shutterEnabled && it.mode == CaptureMode.PRO && canDoIt(it.lens!!) }
        waitFor(5_000) { it.controls.manual.exposure != null }
        withContext(Dispatchers.Main) {
            if (shutterNs != null) viewModel.context.setControls {
                copy(manual = manual.copy(exposure = manual.exposure!!.copy(shutterNs = shutterNs)))
            }
            viewModel.onShutter()
        }
    }

    private suspend fun stopAndCheck() {
        val shots = viewModel.state.value.series.trail!!.shots
        val stopped = SystemClock.elapsedRealtime()
        withContext(Dispatchers.Main) { viewModel.onShutter() }
        // After leaving the app there would be no more than 10 s.
        waitFor(10_000) { it.shots.isNotEmpty() && it.message != null }
        Log.i("StarTrails", "saved after ${SystemClock.elapsedRealtime() - stopped} ms")
        // The emulator finishes the exposures it has begun, which takes long.
        val ended = waitFor(40_000) { !it.series.isRunning }
        Log.i("StarTrails", "camera ready after ${SystemClock.elapsedRealtime() - stopped} ms")
        val message = ended.message as CaptureMessage.Note
        assertEquals(R.string.trails_saved, message.text)
        assertTrue("${message.args}", message.args.single() as Int >= shots)
        assertEquals(1, ended.shots.size)
        val file = photos.listFiles()!!.single()
        val size = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, size)
        assertTrue("${size.outWidth}x${size.outHeight}", size.outWidth > 640 && size.outHeight > 480)
        assertEquals("No copy is left", emptyList<String>(), copies.list().orEmpty().toList())
    }

    @Test
    fun severalShotsBecomeOnePhoto() = runBlocking {
        start(shutterNs = 500_000_000)
        val running = waitFor(30_000) { (it.series.trail?.shots ?: 0) >= 3 }
        assertNotNull(running.series.trail!!.picture)
        stopAndCheck()
        assertNull(viewModel.state.value.series.trail)
        waitFor(5_000) { it.engine == EngineState.Previewing && it.shutterEnabled }
        Unit
    }

    /** Takes minutes, so it runs only by name with `-e trailSeconds 180`. The log shows the memory. */
    @Test
    fun memoryDoesNotGrow() = runBlocking {
        val seconds = InstrumentationRegistry.getArguments().getString("trailSeconds")?.toInt()
        assumeTrue("Only on request", seconds != null)
        start(shutterNs = null)
        val memory = mutableListOf<Long>()
        while (true) {
            val state = waitFor(60_000) { (it.series.trail?.shots ?: 0) > memory.size }
            memory += Debug.getPss() / 1_024
            Log.i("StarTrails", "shot ${state.series.trail!!.shots} at ${state.series.trail.seconds} s: ${memory.last()} MB")
            if (state.series.trail.seconds >= seconds!!) break
        }
        stopAndCheck()
        val settled = memory[2]
        assertTrue("$memory", memory.drop(3).all { it < settled + settled / 4 })
    }
}
