// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.feature.capture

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

    @Before
    fun setUp() = Dispatchers.setMain(StandardTestDispatcher())

    @After
    fun tearDown() = Dispatchers.resetMain()

    /** Opens the camera in video mode and keeps the state up to date, as the screen would. */
    private fun TestScope.inVideoMode(): CaptureViewModel {
        val viewModel = CaptureViewModel(engine, FakeSaver(), videos, settings, location, { microphoneAllowed })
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
    fun `video mode opens with the usual quality until another is chosen`() = runTest {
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
    fun `quality that a lens lacks falls back to the usual one`() = runTest {
        settings.update { it.copy(video = uhd) }
        val viewModel = inVideoMode()
        viewModel.onFlipCamera()
        runCurrent()
        assertEquals("1", engine.config?.lens?.cameraId)
        assertEquals(fullHd, engine.config?.video)
    }

    @Test
    fun `chosen quality survives a switch to a lens with another bit rate`() = runTest {
        val frontUhd = uhd.copy(bitRate = 30_000_000)
        engine.lenses.value = listOf(back, front.copy(videoProfiles = listOf(frontUhd, fullHd)))
        settings.update { it.copy(video = uhd) }
        val viewModel = inVideoMode()
        viewModel.onFlipCamera()
        runCurrent()
        assertEquals(frontUhd, engine.config?.video)
    }

    @Test
    fun `lens without video stays in photo mode`() = runTest {
        engine.lenses.value = listOf(testLens())
        val viewModel = inVideoMode()
        assertEquals(CaptureMode.PHOTO, engine.config?.mode)
        assertEquals(CaptureMode.PHOTO, viewModel.state.value.mode)
        assertFalse(viewModel.state.value.canRecord)
    }

    @Test
    fun `shutter starts and stops a clip`() = runTest {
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
    fun `clip keeps the privacy it was started with`() = runTest {
        val viewModel = recording()
        settings.update { it.copy(privacy = PrivacyLevel.STANDARD) }
        viewModel.onShutter()
        runCurrent()
        assertEquals("finish PRIVATE true", videos.events.last())
    }

    @Test
    fun `without the microphone the clip is silent and says so`() = runTest {
        microphoneAllowed = false
        val viewModel = recording()
        assertFalse(engine.recording!!.withAudio)
        assertEquals(CaptureMessage.RecordingWithoutSound, viewModel.state.value.message)
    }

    @Test
    fun `clip that ends by itself is saved and says why`() = runTest {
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
    fun `failed save matters more than why recording ended`() = runTest {
        videos.result = SaveResult.Failed(outOfSpace = false)
        val viewModel = recording()
        engine.interruptRecording()
        runCurrent()
        assertEquals(CaptureMessage.SaveFailed, viewModel.state.value.message)
    }

    @Test
    fun `leaving stops and saves once`() = runTest {
        val viewModel = recording()
        viewModel.onStop()
        runCurrent()
        assertEquals(EngineState.Closed, engine.state.value)
        assertEquals(listOf("begin PRIVATE null", "finish PRIVATE true"), videos.events)
        assertNull(viewModel.state.value.message)
    }

    @Test
    fun `leaving while a clip starts still saves it`() = runTest {
        val viewModel = inVideoMode()
        viewModel.onShutter()
        viewModel.onStop()
        runCurrent()
        assertEquals(EngineState.Closed, engine.state.value)
        assertEquals(videos.events.count { it.startsWith("begin") }, videos.events.count { it.startsWith("finish") })
    }

    @Test
    fun `mode and lens stay fixed while recording`() = runTest {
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
    fun `clock leaves out pauses`() = runTest {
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
    fun `no clip is started without room or storage`() = runTest {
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
    fun `failed start leaves no file behind`() = runTest {
        engine.failNextRecording(FailureReason.DEVICE_ERROR)
        val viewModel = inVideoMode()
        viewModel.onShutter()
        runCurrent()
        assertEquals(listOf("begin PRIVATE null", "discard"), videos.events)
        assertEquals(CaptureMessage.RecordingFailed, viewModel.state.value.message)
    }

    @Test
    fun `location is read only for standard clips with location turned on`() = runTest {
        recording()
        assertEquals(0, location.requests)
    }

    @Test
    fun `location is ready before recording starts`() = runTest {
        settings.update { it.copy(privacy = PrivacyLevel.STANDARD, saveLocation = true) }
        inVideoMode()
        assertEquals(1, location.requests)
    }
}
