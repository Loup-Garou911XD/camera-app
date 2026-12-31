// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.feature.capture

import androidx.lifecycle.viewModelScope
import io.github.loupgarou911xd.camera.core.camera.CaptureMode
import io.github.loupgarou911xd.camera.core.camera.EngineState
import io.github.loupgarou911xd.camera.core.camera.Facing
import io.github.loupgarou911xd.camera.core.camera.FailureReason
import io.github.loupgarou911xd.camera.core.camera.FakeCameraEngine
import io.github.loupgarou911xd.camera.core.camera.LensChoice
import io.github.loupgarou911xd.camera.core.camera.StopCause
import io.github.loupgarou911xd.camera.core.camera.testLens
import io.github.loupgarou911xd.camera.core.media.SaveResult
import io.github.loupgarou911xd.camera.core.settings.PixelSize
import io.github.loupgarou911xd.camera.core.settings.PrivacyLevel
import io.github.loupgarou911xd.camera.core.settings.VideoCodec
import io.github.loupgarou911xd.camera.core.settings.VideoProfile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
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
class VideoViewModelTest {
    private val fullHd = VideoProfile(PixelSize(1920, 1080), 30, VideoCodec.H264, 16_000_000)
    private val uhd = VideoProfile(PixelSize(3840, 2160), 30, VideoCodec.H264, 40_000_000)
    private val back = testLens(id = "0", videoProfiles = listOf(uhd, fullHd))
    private val front = testLens(id = "1", facing = Facing.FRONT, videoProfiles = listOf(fullHd))
    private val engine = FakeCameraEngine(listOf(back, front))
    private val settings = FakeSettings()
    private val location = FakeLocation()
    private val videos = FakeVideoSaver()
    private var microphoneAllowed = true
    private val opened = mutableListOf<CaptureViewModel>()

    @Before
    fun setUp() = Dispatchers.setMain(StandardTestDispatcher())

    @After
    fun tearDown() = Dispatchers.resetMain()

    /** Closes the screen at the end. Otherwise the clock of an open clip would keep the test running forever. */
    private fun videoTest(body: suspend TestScope.() -> Unit) = runTest {
        try {
            body()
        } finally {
            opened.forEach { it.viewModelScope.cancel() }
        }
    }

    /** Opens the camera in video mode and keeps the state up to date, as the screen would. */
    private fun TestScope.inVideoMode(): CaptureViewModel {
        val viewModel = CaptureViewModel(engine, FakeSaver(), videos, settings, location, { microphoneAllowed }, FakeEncoder, FakeSeriesHost())
        opened += viewModel
        viewModel.timeSource = testScheduler.timeSource
        backgroundScope.launch { viewModel.state.collect {} }
        viewModel.onStart()
        runCurrent()
        viewModel.onMode(CaptureMode.VIDEO)
        runCurrent()
        return viewModel
    }

    private fun TestScope.recording() = inVideoMode().also {
        it.onShutter()
        runCurrent()
        assertEquals(EngineState.Recording(paused = false), engine.state.value)
    }

    @Test
    fun `video mode opens with the usual quality until another is chosen`() = videoTest {
        val viewModel = inVideoMode()
        assertEquals(CaptureMode.VIDEO, engine.config?.mode)
        assertEquals(fullHd, engine.config?.video)
        assertEquals(CaptureMode.VIDEO, viewModel.state.value.mode)

        settings.update { it.copy(video = uhd, stabilize = false) }
        runCurrent()
        assertEquals(uhd, engine.config?.video)
        assertFalse(engine.config!!.stabilize)
    }

    @Test
    fun `quality that a lens lacks falls back to the usual one`() = videoTest {
        settings.update { it.copy(video = uhd) }
        val viewModel = inVideoMode()
        viewModel.onFlipCamera()
        runCurrent()
        assertEquals("1", engine.config?.lens?.cameraId)
        assertEquals(fullHd, engine.config?.video)
    }

    @Test
    fun `chosen quality survives a switch to a lens with another bit rate`() = videoTest {
        val frontUhd = uhd.copy(bitRate = 30_000_000)
        engine.lenses.value = listOf(back, front.copy(videoProfiles = listOf(frontUhd, fullHd)))
        settings.update { it.copy(video = uhd) }
        val viewModel = inVideoMode()
        viewModel.onFlipCamera()
        runCurrent()
        assertEquals(frontUhd, engine.config?.video)
    }

    @Test
    fun `lens without video stays in photo mode`() = videoTest {
        engine.lenses.value = listOf(testLens())
        val viewModel = inVideoMode()
        assertEquals(CaptureMode.PHOTO, engine.config?.mode)
        assertEquals(CaptureMode.PHOTO, viewModel.state.value.mode)
        assertFalse(viewModel.state.value.canRecord)
    }

    @Test
    fun `scan mode reads codes and takes no pictures`() = videoTest {
        val viewModel = inVideoMode()
        assertTrue(viewModel.state.value.canScan)
        viewModel.onMode(CaptureMode.SCAN)
        runCurrent()
        assertEquals(CaptureMode.SCAN, engine.config?.mode)
        assertNull(engine.config?.video)
        assertEquals(CaptureMode.SCAN, viewModel.state.value.mode)
        assertFalse(viewModel.state.value.shutterEnabled)

        viewModel.onShutter()
        runCurrent()
        assertEquals(0, engine.captures)
        assertTrue(videos.events.isEmpty())
    }

    @Test
    fun `lens without small pictures cannot scan`() = videoTest {
        engine.lenses.value = listOf(testLens(yuvSizes = listOf(PixelSize(4000, 3000))))
        val viewModel = inVideoMode()
        viewModel.onMode(CaptureMode.SCAN)
        runCurrent()
        assertFalse(viewModel.state.value.canScan)
        assertEquals(CaptureMode.PHOTO, engine.config?.mode)
    }

    @Test
    fun `shutter starts and stops a clip`() = videoTest {
        val viewModel = recording()
        assertTrue(engine.recording!!.withAudio)
        assertTrue(viewModel.state.value.shutterEnabled)

        viewModel.onShutter()
        runCurrent()
        assertEquals(EngineState.Previewing, engine.state.value)
        assertEquals(listOf("begin PRIVATE null", "finish PRIVATE true"), videos.events)
        assertEquals("content://clip", viewModel.state.value.lastShot)
        assertNull(viewModel.state.value.message)
    }

    @Test
    fun `clip keeps the privacy it was started with`() = videoTest {
        val viewModel = recording()
        settings.update { it.copy(privacy = PrivacyLevel.STANDARD) }
        viewModel.onShutter()
        runCurrent()
        assertEquals("finish PRIVATE true", videos.events.last())
    }

    @Test
    fun `without the microphone the clip is silent and says so`() = videoTest {
        microphoneAllowed = false
        val viewModel = recording()
        assertFalse(engine.recording!!.withAudio)
        assertEquals(CaptureMessage.RecordingWithoutSound, viewModel.state.value.message)
    }

    @Test
    fun `clip that ends by itself is saved and says why`() = videoTest {
        val viewModel = recording()
        engine.interruptRecording(StopCause.INTERRUPTED)
        runCurrent()
        assertEquals("finish PRIVATE true", videos.events.last())
        assertEquals("content://clip", viewModel.state.value.lastShot)
        assertEquals(CaptureMessage.RecordingInterrupted, viewModel.state.value.message)

        viewModel.onShutter()
        runCurrent()
        engine.interruptRecording(StopCause.NO_SPACE)
        runCurrent()
        assertEquals(CaptureMessage.RecordingRanOutOfSpace, viewModel.state.value.message)
    }

    @Test
    fun `failed save matters more than why recording ended`() = videoTest {
        videos.result = SaveResult.Failed(outOfSpace = false)
        val viewModel = recording()
        engine.interruptRecording()
        runCurrent()
        assertEquals(CaptureMessage.SaveFailed, viewModel.state.value.message)
    }

    @Test
    fun `leaving stops and saves once`() = videoTest {
        val viewModel = recording()
        viewModel.onStop()
        runCurrent()
        assertEquals(EngineState.Closed, engine.state.value)
        assertEquals(listOf("begin PRIVATE null", "finish PRIVATE true"), videos.events)
        assertNull(viewModel.state.value.message)
    }

    @Test
    fun `leaving while a clip starts still saves it`() = videoTest {
        val viewModel = inVideoMode()
        viewModel.onShutter()
        viewModel.onStop()
        runCurrent()
        assertEquals(EngineState.Closed, engine.state.value)
        assertEquals(videos.events.count { it.startsWith("begin") }, videos.events.count { it.startsWith("finish") })
    }

    @Test
    fun `mode and lens stay fixed while recording`() = videoTest {
        val viewModel = recording()
        val config = engine.config
        viewModel.onMode(CaptureMode.PHOTO)
        viewModel.onFlipCamera()
        viewModel.onLens(LensChoice(front, 1f, "1x"))
        runCurrent()
        assertEquals(config, engine.config)
        assertEquals(EngineState.Recording(paused = false), engine.state.value)

        viewModel.onZoom(3f)
        assertEquals(3f, engine.controls.zoom, 0f)
    }

    @Test
    fun `clock leaves out pauses`() = videoTest {
        val viewModel = recording()
        advanceTimeBy(5_100)
        assertEquals(5, viewModel.state.value.recordedSeconds)

        viewModel.onPause()
        runCurrent()
        assertEquals(EngineState.Recording(paused = true), engine.state.value)
        advanceTimeBy(60_000)
        assertEquals(5, viewModel.state.value.recordedSeconds)

        viewModel.onPause()
        runCurrent()
        advanceTimeBy(3_000)
        assertEquals(8, viewModel.state.value.recordedSeconds)

        viewModel.onShutter()
        runCurrent()
        assertNull(viewModel.state.value.recordedSeconds)
    }

    @Test
    fun `no clip is started without room or storage`() = videoTest {
        videos.hasSpace = false
        val viewModel = inVideoMode()
        viewModel.onShutter()
        runCurrent()
        assertEquals(CaptureMessage.StorageFull, viewModel.state.value.message)

        videos.hasSpace = true
        videos.canCreate = false
        viewModel.onShutter()
        runCurrent()
        assertEquals(CaptureMessage.SaveFailed, viewModel.state.value.message)
        assertEquals(EngineState.Previewing, engine.state.value)
        assertTrue(videos.events.isEmpty())
    }

    @Test
    fun `failed start leaves no file behind`() = videoTest {
        engine.failNextRecording(FailureReason.DEVICE_ERROR)
        val viewModel = inVideoMode()
        viewModel.onShutter()
        runCurrent()
        assertEquals(listOf("begin PRIVATE null", "discard"), videos.events)
        assertEquals(CaptureMessage.RecordingFailed, viewModel.state.value.message)
    }

    @Test
    fun `location is read only for standard clips with location turned on`() = videoTest {
        recording()
        assertEquals(0, location.requests)
    }

    @Test
    fun `location is ready before recording starts`() = videoTest {
        settings.update { it.copy(privacy = PrivacyLevel.STANDARD, saveLocation = true) }
        inVideoMode()
        assertEquals(1, location.requests)
    }
}
