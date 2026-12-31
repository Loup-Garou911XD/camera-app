// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.core.camera

import io.github.loupgarou911xd.camera.core.settings.StillFormat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class FakeCameraEngineTest {
    private val engine = FakeCameraEngine(listOf(testLens()))
    private val photo = SessionConfig(LensId("0"), CaptureMode.PHOTO, StillFormat.JPEG, video = null)

    @Test
    fun `open moves through Closed, Opening and Previewing`() = runTest {
        val states = mutableListOf<EngineState>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { engine.state.toList(states) }

        engine.open(photo)

        assertEquals(listOf(EngineState.Closed, EngineState.Opening, EngineState.Previewing), states)
    }

    @Test
    fun `capture before Previewing throws`() = runTest {
        val error = runCatching { engine.capture(StillRequest(0)) }.exceptionOrNull()

        assertNull((error as EngineException).reason)
        assertEquals(0, engine.captures)
    }

    @Test
    fun `capture while Previewing is counted`() = runTest {
        engine.open(photo)
        engine.capture(StillRequest(0)).close()

        assertEquals(1, engine.captures)
    }

    @Test
    fun `photos of a turn come uncompressed unless the camera refuses`() = runTest {
        engine.open(photo.copy(mode = CaptureMode.PANORAMA))
        assertEquals(true, engine.uncompressed.value)
        engine.refusesMerging = true
        engine.open(photo.copy(mode = CaptureMode.PANORAMA))
        assertEquals(false, engine.uncompressed.value)
    }

    @Test
    fun `failNext makes only the next open fail`() = runTest {
        engine.failNext(FailureReason.IN_USE)

        engine.open(photo)
        assertEquals(EngineState.Failed(FailureReason.IN_USE), engine.state.value)

        engine.open(photo)
        assertEquals(EngineState.Previewing, engine.state.value)
    }

    @Test
    fun `interrupted recording is reported and preview returns`() = runTest {
        val ended = mutableListOf<RecordingResult>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { engine.recordingEnded.toList(ended) }
        engine.open(photo.copy(mode = CaptureMode.VIDEO))
        engine.beginRecording()

        engine.interruptRecording()

        assertEquals(StopCause.INTERRUPTED, ended.single().cause)
        assertEquals(EngineState.Previewing, engine.state.value)
    }
}
