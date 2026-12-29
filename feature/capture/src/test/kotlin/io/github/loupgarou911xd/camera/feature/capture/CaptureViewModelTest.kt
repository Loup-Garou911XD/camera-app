// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.feature.capture

import io.github.loupgarou911xd.camera.core.camera.EngineState
import io.github.loupgarou911xd.camera.core.camera.Facing
import io.github.loupgarou911xd.camera.core.camera.FailureReason
import io.github.loupgarou911xd.camera.core.camera.FakeCameraEngine
import io.github.loupgarou911xd.camera.core.camera.LensCapabilities
import io.github.loupgarou911xd.camera.core.camera.testLens
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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

    private fun engine(vararg lenses: LensCapabilities) = FakeCameraEngine(lenses.toList())

    @Test
    fun `start opens the main back camera`() = runTest {
        val engine = engine(front, back)
        CaptureViewModel(engine).onStart()
        advanceUntilIdle()

        assertEquals("0", engine.config?.lens?.cameraId)
        assertEquals(EngineState.Previewing, engine.state.value)
    }

    @Test
    fun `start uses the front camera when it is the only one`() = runTest {
        val engine = engine(front)
        CaptureViewModel(engine).onStart()
        advanceUntilIdle()

        assertEquals("1", engine.config?.lens?.cameraId)
    }

    @Test
    fun `start waits until the cameras are known`() = runTest {
        val engine = engine()
        CaptureViewModel(engine).onStart()
        advanceUntilIdle()
        assertNull(engine.config)

        engine.lenses.value = listOf(back)
        advanceUntilIdle()
        assertEquals(EngineState.Previewing, engine.state.value)
    }

    @Test
    fun `stop right after start leaves the camera closed`() = runTest {
        val engine = engine(back)
        val viewModel = CaptureViewModel(engine)
        viewModel.onStart()
        viewModel.onStop()
        advanceUntilIdle()

        assertEquals(EngineState.Closed, engine.state.value)
    }

    @Test
    fun `retry reopens after a failure`() = runTest {
        val engine = engine(back)
        engine.failNext(FailureReason.IN_USE)
        val viewModel = CaptureViewModel(engine)
        viewModel.onStart()
        advanceUntilIdle()
        assertEquals(EngineState.Failed(FailureReason.IN_USE), engine.state.value)

        viewModel.onRetry()
        advanceUntilIdle()
        assertEquals(EngineState.Previewing, engine.state.value)
    }
}
