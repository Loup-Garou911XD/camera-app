// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.feature.capture

import androidx.lifecycle.viewModelScope
import io.github.loupgarou911xd.camera.core.camera.CaptureControls
import io.github.loupgarou911xd.camera.core.camera.EngineState
import io.github.loupgarou911xd.camera.core.camera.Facing
import io.github.loupgarou911xd.camera.core.camera.FailureReason
import io.github.loupgarou911xd.camera.core.camera.FakeCameraEngine
import io.github.loupgarou911xd.camera.core.camera.LensCapabilities
import io.github.loupgarou911xd.camera.core.camera.testLens
import io.github.loupgarou911xd.camera.core.media.SaveResult
import io.github.loupgarou911xd.camera.core.settings.AppSettings
import io.github.loupgarou911xd.camera.core.settings.PrivacyLevel
import io.github.loupgarou911xd.camera.core.settings.StillFormat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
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
class CaptureViewModelTest {
    private val front = testLens(id = "1", facing = Facing.FRONT)
    private val back = testLens(id = "0")

    @Before
    fun setUp() = Dispatchers.setMain(StandardTestDispatcher())

    @After
    fun tearDown() = Dispatchers.resetMain()

    private val settings = FakeSettings()
    private val saver = FakeSaver()
    private val location = FakeLocation()

    private fun viewModel(engine: FakeCameraEngine) = CaptureViewModel(
        engine, saver, FakeVideoSaver(), settings, location, { true }, FakeEncoder, FakeSeriesHost(),
    )

    /** Starts the camera and keeps the state up to date, as the screen would. */
    private fun TestScope.started(engine: FakeCameraEngine): CaptureViewModel {
        val viewModel = viewModel(engine)
        backgroundScope.launch { viewModel.state.collect {} }
        viewModel.onStart()
        runCurrent()
        return viewModel
    }

    private fun engine(vararg lenses: LensCapabilities) = FakeCameraEngine(lenses.toList())

    @Test
    fun `start opens the main back camera`() = runTest {
        val engine = engine(front, back)
        viewModel(engine).onStart()
        advanceUntilIdle()

        assertEquals("0", engine.config?.lens?.cameraId)
        assertEquals(EngineState.Previewing, engine.state.value)
    }

    @Test
    fun `start uses the front camera when it is the only one`() = runTest {
        val engine = engine(front)
        viewModel(engine).onStart()
        advanceUntilIdle()

        assertEquals("1", engine.config?.lens?.cameraId)
    }

    @Test
    fun `start waits until the cameras are known`() = runTest {
        val engine = engine()
        viewModel(engine).onStart()
        advanceUntilIdle()
        assertNull(engine.config)

        engine.lenses.value = listOf(back)
        advanceUntilIdle()
        assertEquals(EngineState.Previewing, engine.state.value)
    }

    @Test
    fun `stop right after start leaves the camera closed`() = runTest {
        val engine = engine(back)
        val viewModel = viewModel(engine)
        viewModel.onStart()
        viewModel.onStop()
        advanceUntilIdle()

        assertEquals(EngineState.Closed, engine.state.value)
    }

    @Test
    fun `retry reopens after a failure`() = runTest {
        val engine = engine(back)
        engine.failNext(FailureReason.IN_USE)
        val viewModel = viewModel(engine)
        viewModel.onStart()
        advanceUntilIdle()
        assertEquals(EngineState.Failed(FailureReason.IN_USE), engine.state.value)

        viewModel.onRetry()
        advanceUntilIdle()
        assertEquals(EngineState.Previewing, engine.state.value)
    }

    @Test
    fun `shutter saves a photo with the current settings`() = runTest {
        settings.settings.value = AppSettings(format = StillFormat.HEIC, quality = 80, folderUri = "content://tree")
        val viewModel = started(engine(back))
        viewModel.onDeviceRotation(90)
        viewModel.onShutter()
        runCurrent()

        val job = saver.jobs.single()
        assertEquals(StillFormat.HEIC, job.format)
        assertEquals(80, job.quality)
        assertEquals("content://tree", job.folderUri)
        assertEquals(PrivacyLevel.PRIVATE, job.privacy)
        assertEquals(90, job.rotation)
        assertEquals("content://1", viewModel.state.value.lastShot)
    }

    @Test
    fun `shutter while opening captures nothing`() = runTest {
        val engine = engine(back)
        val viewModel = viewModel(engine)
        viewModel.onStart()
        viewModel.onShutter()
        advanceUntilIdle()

        assertEquals(0, engine.captures)
    }

    @Test
    fun `shutter during a lens switch captures nothing`() = runTest {
        val engine = engine(back, front)
        val viewModel = started(engine)
        viewModel.onFlipCamera()
        viewModel.onShutter()
        runCurrent()

        assertEquals("1", engine.config?.lens?.cameraId)
        assertEquals(0, engine.captures)
    }

    @Test
    fun `second press during a capture is ignored`() = runTest {
        val engine = engine(back)
        val viewModel = started(engine)
        viewModel.onShutter()
        viewModel.onShutter()
        runCurrent()
        assertEquals(1, engine.captures)

        viewModel.onShutter()
        runCurrent()
        assertEquals(2, engine.captures)
    }

    @Test
    fun `timer counts down before the photo`() = runTest {
        settings.settings.value = AppSettings(timerSeconds = 3)
        val engine = engine(back)
        val viewModel = started(engine)
        viewModel.onShutter()

        for (left in listOf(3, 2, 1)) {
            runCurrent()
            assertEquals(left, viewModel.state.value.countdown)
            assertEquals(0, engine.captures)
            advanceTimeBy(1_000)
        }
        runCurrent()
        assertNull(viewModel.state.value.countdown)
        assertEquals(1, engine.captures)
    }

    @Test
    fun `pressing again or leaving stops the timer`() = runTest {
        settings.settings.value = AppSettings(timerSeconds = 3)
        val engine = engine(back)
        val viewModel = started(engine)
        for (stop in listOf(viewModel::onShutter, viewModel::onStop)) {
            viewModel.onShutter()
            runCurrent()
            stop()
            advanceTimeBy(5_000)
            runCurrent()
            assertNull(viewModel.state.value.countdown)
        }
        assertEquals(0, engine.captures)
    }

    @Test
    fun `busy saver disables the shutter`() = runTest {
        val engine = engine(back)
        val viewModel = started(engine)
        assertTrue(viewModel.state.value.shutterEnabled)

        saver.busy.value = true
        runCurrent()
        assertFalse(viewModel.state.value.shutterEnabled)
        viewModel.onShutter()
        runCurrent()
        assertEquals(0, engine.captures)
    }

    @Test
    fun `photo that cannot be cleaned is saved only if the user agrees`() = runTest {
        var savedAsIs = 0
        saver.result = SaveResult.StripFailed {
            savedAsIs++
            SaveResult.Saved("content://2", usedFallbackFolder = false)
        }
        val viewModel = started(engine(back))
        viewModel.onShutter()
        runCurrent()
        assertEquals(CaptureMessage.CannotRemoveDetails, viewModel.state.value.message)
        assertNull(viewModel.state.value.lastShot)

        viewModel.onSaveAsIs()
        runCurrent()
        assertEquals(1, savedAsIs)
        assertEquals("content://2", viewModel.state.value.lastShot)
        assertNull(viewModel.state.value.message)
    }

    @Test
    fun `leaving does not close the camera of the next screen`() = runTest {
        val engine = engine(back)
        val old = started(engine)
        val new = started(engine)
        old.onStop()
        advanceUntilIdle()
        assertEquals(EngineState.Previewing, engine.state.value)

        new.onStop()
        advanceUntilIdle()
        assertEquals(EngineState.Closed, engine.state.value)
    }

    @Test
    fun `photo is saved when the screen closes right after the shutter`() = runTest {
        val engine = engine(back)
        engine.exposure = CompletableDeferred()
        val viewModel = started(engine)
        viewModel.onShutter()
        runCurrent()
        viewModel.onStop()
        viewModel.viewModelScope.cancel()
        runCurrent()
        engine.exposure!!.complete(Unit)
        runCurrent()

        assertEquals(1, saver.jobs.size)
        assertEquals(EngineState.Closed, engine.state.value)
    }

    @Test
    fun `photo is saved when the lens changes right after the shutter`() = runTest {
        val engine = engine(front, back)
        engine.exposure = CompletableDeferred()
        val viewModel = started(engine)
        viewModel.onShutter()
        runCurrent()
        viewModel.onFlipCamera()
        runCurrent()
        engine.exposure!!.complete(Unit)
        runCurrent()

        assertEquals(1, saver.jobs.size)
        assertEquals("1", engine.config?.lens?.cameraId)
        assertEquals(EngineState.Previewing, engine.state.value)
    }

    @Test
    fun `shutter looks ready only when it works`() = runTest {
        val engine = engine(front, back)
        engine.exposure = CompletableDeferred()
        val viewModel = started(engine)
        assertTrue(viewModel.state.value.shutterEnabled)

        // The camera waits for the photo before it switches, and ignores the shutter until it has.
        viewModel.onShutter()
        runCurrent()
        viewModel.onFlipCamera()
        runCurrent()
        assertFalse(viewModel.state.value.shutterEnabled)
        engine.exposure!!.complete(Unit)
        runCurrent()
        assertTrue(viewModel.state.value.shutterEnabled)

        viewModel.onStop()
        runCurrent()
        assertFalse(viewModel.state.value.shutterEnabled)
    }

    @Test
    fun `photo that never arrives does not keep the camera open, and is reported`() = runTest {
        val engine = engine(back)
        engine.exposure = CompletableDeferred()
        val viewModel = started(engine)
        viewModel.onShutter()
        runCurrent()
        viewModel.onStop()
        advanceTimeBy(10_001)
        runCurrent()
        assertEquals(EngineState.Closed, engine.state.value)

        engine.exposure!!.complete(Unit)
        runCurrent()
        assertEquals(CaptureMessage.CaptureFailed, viewModel.state.value.message)
    }

    @Test
    fun `each file that cannot be cleaned gets its own answer`() = runTest {
        val events = mutableListOf<String>()
        fun offer(name: String) = SaveResult.StripFailed(discard = { events += "discard $name" }) {
            events += "save $name"
            SaveResult.Saved("content://$name", usedFallbackFolder = false)
        }
        val viewModel = started(engine(back))
        for (name in listOf("a", "b")) {
            saver.result = offer(name)
            viewModel.onShutter()
            runCurrent()
        }
        // Another message must not take the place of the question, nor answer it.
        saver.result = SaveResult.Failed(outOfSpace = true)
        viewModel.onShutter()
        runCurrent()
        viewModel.onMessageShown()
        runCurrent()
        assertEquals(CaptureMessage.CannotRemoveDetails, viewModel.state.value.message)
        assertEquals(emptyList<String>(), events)

        viewModel.onDoNotSave()
        runCurrent()
        assertEquals(listOf("discard a"), events)
        assertEquals(CaptureMessage.CannotRemoveDetails, viewModel.state.value.message)
        viewModel.onSaveAsIs()
        runCurrent()
        assertEquals(listOf("discard a", "save b"), events)
        assertNull(viewModel.state.value.message)
    }

    @Test
    fun `dismissing the offer saves nothing`() = runTest {
        saver.result = SaveResult.StripFailed { error("Must not be saved") }
        val viewModel = started(engine(back))
        viewModel.onShutter()
        runCurrent()
        viewModel.onDoNotSave()
        viewModel.onSaveAsIs()
        runCurrent()

        assertNull(viewModel.state.value.message)
    }

    @Test
    fun `save problems are reported`() = runTest {
        val viewModel = started(engine(back))
        val expected = mapOf(
            SaveResult.Failed(outOfSpace = true) to CaptureMessage.StorageFull,
            SaveResult.Failed(outOfSpace = false) to CaptureMessage.SaveFailed,
            SaveResult.Saved("content://3", usedFallbackFolder = true) to CaptureMessage.UsedDefaultFolder,
        )
        for ((result, message) in expected) {
            saver.result = result
            viewModel.onShutter()
            runCurrent()
            assertEquals(message, viewModel.state.value.message)
        }
    }

    @Test
    fun `location is read only for standard photos with location turned on`() = runTest {
        val viewModel = started(engine(back))
        for (privacy in PrivacyLevel.entries) for (enabled in listOf(false, true)) {
            settings.settings.value = AppSettings(privacy = privacy, saveLocation = enabled)
            runCurrent()
            location.requests = 0
            viewModel.onShutter()
            runCurrent()
            val wanted = privacy == PrivacyLevel.STANDARD && enabled
            assertEquals("$privacy $enabled", if (wanted) 1 else 0, location.requests)
        }
    }

    @Test
    fun `lens button changes the lens and its zoom`() = runTest {
        val wide = testLens(id = "2", focalLengthMm = 3f)
        val engine = engine(back, wide)
        val viewModel = started(engine)
        assertEquals(listOf("0.6x", "1x"), viewModel.state.value.choices.map { it.label })

        viewModel.onZoom(4f)
        viewModel.onLens(viewModel.state.value.choices.first())
        runCurrent()
        assertEquals("2", engine.config?.lens?.cameraId)
        assertEquals(1f, engine.controls.zoom)
    }

    @Test
    fun `controls stay within the lens and reset on a new one`() = runTest {
        val engine = engine(back, front)
        val viewModel = started(engine)
        viewModel.onZoom(99f)
        viewModel.onExposure(99)
        runCurrent()
        assertEquals(back.zoomMax, engine.controls.zoom)
        assertEquals(back.evMax, engine.controls.evIndex)

        viewModel.onFlipCamera()
        runCurrent()
        assertEquals(CaptureControls(), engine.controls)
    }

    @Test
    fun `changing the photo format reopens the camera with it`() = runTest {
        val engine = engine(back)
        started(engine)
        settings.settings.value = AppSettings(format = StillFormat.PNG)
        runCurrent()

        assertEquals(StillFormat.PNG, engine.config?.format)
        assertEquals(EngineState.Previewing, engine.state.value)
    }
}
