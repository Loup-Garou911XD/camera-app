// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.core.camera

import android.Manifest
import android.content.Context
import android.graphics.ImageFormat
import android.hardware.camera2.CameraManager
import android.media.ImageReader
import android.media.MediaMetadataRetriever
import android.os.ParcelFileDescriptor
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.rule.GrantPermissionRule
import io.github.loupgarou911xd.camera.core.camera.camera2.Camera2Engine
import io.github.loupgarou911xd.camera.core.camera.camera2.CapabilityReader
import io.github.loupgarou911xd.camera.core.settings.StillFormat
import io.github.loupgarou911xd.camera.core.settings.VideoProfile
import java.io.File
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RecordingTest {
    @get:Rule
    val permission: GrantPermissionRule =
        GrantPermissionRule.grant(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO)

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val scope = CoroutineScope(Dispatchers.Default)
    private val readers = mutableListOf<ImageReader>()
    private val clip = File(context.cacheDir, "recording-test.mp4")
    private lateinit var engine: Camera2Engine
    private lateinit var profile: VideoProfile

    @Before
    fun setUp() {
        engine = Camera2Engine(context, QuirkRegistry.Default)
        scope.launch {
            engine.previewSize.collect { size ->
                if (size == null) return@collect
                val reader = ImageReader.newInstance(size.width, size.height, ImageFormat.PRIVATE, 3)
                reader.setOnImageAvailableListener({ it.acquireLatestImage()?.close() }, context.mainThreadHandler())
                readers += reader
                engine.attachPreview(PreviewTarget(reader.surface, size))
            }
        }
        val lens = CapabilityReader(context.getSystemService(CameraManager::class.java)).readAll().first()
        profile = VideoProfiles.default(lens.videoProfiles)!!
        runBlocking { engine.open(SessionConfig(lens.id, CaptureMode.VIDEO, StillFormat.JPEG, profile)) }
        assertEquals(EngineState.Previewing, engine.state.value)
    }

    @After
    fun tearDown() {
        runBlocking { engine.close() }
        engine.release()
        scope.cancel()
        readers.forEach { it.close() }
        clip.delete()
    }

    private fun Context.mainThreadHandler() = android.os.Handler(mainLooper)

    private suspend fun start(withAudio: Boolean = false) {
        val mode = ParcelFileDescriptor.MODE_READ_WRITE or ParcelFileDescriptor.MODE_CREATE or
            ParcelFileDescriptor.MODE_TRUNCATE
        ParcelFileDescriptor.open(clip, mode).use {
            engine.startRecording(RecordingTarget(it, deviceRotation = 0, withAudio = withAudio, location = null))
        }
        assertEquals(EngineState.Recording(paused = false), engine.state.value)
    }

    private fun <T> inspect(read: MediaMetadataRetriever.() -> T): T {
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(clip.path)
            return retriever.read()
        } finally {
            retriever.release()
        }
    }

    private fun MediaMetadataRetriever.number(key: Int) = extractMetadata(key)?.toLong() ?: 0

    @Test
    fun clipHasTheChosenSizeAndSound() = runBlocking {
        start(withAudio = true)
        delay(3_000)
        val result = engine.stopRecording()

        assertEquals(StopCause.USER, result.cause)
        assertTrue(result.hasContent)
        assertEquals(EngineState.Previewing, engine.state.value)
        inspect {
            assertEquals(profile.size.width.toLong(), number(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH))
            assertEquals(profile.size.height.toLong(), number(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT))
            assertEquals("yes", extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO))
            val duration = number(MediaMetadataRetriever.METADATA_KEY_DURATION)
            assertTrue("$duration ms", duration in 1_500..4_500)
        }
    }

    @Test
    fun pausesAreLeftOut() = runBlocking {
        start()
        delay(1_500)
        engine.pauseRecording()
        assertEquals(EngineState.Recording(paused = true), engine.state.value)
        delay(3_000)
        engine.resumeRecording()
        assertEquals(EngineState.Recording(paused = false), engine.state.value)
        delay(1_500)
        val result = engine.stopRecording()

        assertTrue("${result.durationMs} ms reported", result.durationMs in 2_500..4_200)
        val duration = inspect { number(MediaMetadataRetriever.METADATA_KEY_DURATION) }
        assertTrue("$duration ms", duration in 1_500..4_500)
    }

    @Test
    fun stoppingAtOnceIsSafe() = runBlocking {
        start()
        val result = engine.stopRecording()
        if (!result.hasContent) assertFalse(result.durationMs > 1_000)
        assertEquals(EngineState.Previewing, engine.state.value)

        // The camera must be ready for the next clip.
        start()
        delay(2_000)
        assertTrue(engine.stopRecording().hasContent)
    }

    @Test
    fun closingWhileRecordingKeepsTheClip() = runBlocking {
        start()
        val ended = scope.async(start = CoroutineStart.UNDISPATCHED) { engine.recordingEnded.first() }
        delay(2_000)
        engine.close()

        val result = withTimeout(5_000) { ended.await() }
        assertEquals(StopCause.INTERRUPTED, result.cause)
        assertTrue(result.hasContent)
        assertTrue(inspect { number(MediaMetadataRetriever.METADATA_KEY_DURATION) } > 0)
    }

    @Test
    fun recordingNeedsVideoMode() = runBlocking {
        engine.close()
        val error = runCatching { start() }.exceptionOrNull()
        assertTrue("$error", error is EngineException && error.reason == null)
    }

    @Test
    fun recorderThatCannotStartReportsAFailure() = runBlocking {
        engine.beforeStep = { step -> check(step != Camera2Engine.Step.SHOW_RECORDING) }
        val error = runCatching { start() }.exceptionOrNull()
        assertTrue("$error", error is EngineException && error.reason == FailureReason.DEVICE_ERROR)
        assertEquals(EngineState.Previewing, engine.state.value)

        engine.beforeStep = {}
        start()
        delay(1_000)
        assertTrue(engine.stopRecording().hasContent)
    }
}
