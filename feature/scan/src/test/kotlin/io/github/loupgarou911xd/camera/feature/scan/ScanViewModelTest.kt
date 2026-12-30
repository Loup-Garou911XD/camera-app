// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.feature.scan

import io.github.loupgarou911xd.camera.core.camera.FakeCameraEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ScanViewModelTest {
    private var seen: String? = null
    private var decoded = 0

    @Before
    fun setUp() = Dispatchers.setMain(StandardTestDispatcher())

    @After
    fun tearDown() = Dispatchers.resetMain()

    private fun TestScope.viewModel() = ScanViewModel(FakeCameraEngine(emptyList())).also {
        it.background = StandardTestDispatcher(testScheduler)
        it.timeSource = testScheduler.timeSource
        it.decode = {
            decoded++
            seen
        }
    }

    private fun ScanViewModel.frame() = offer { Luma(ByteArray(1), 1, 1) }

    private fun TestScope.show(viewModel: ScanViewModel, code: String?) {
        seen = code
        viewModel.frame()
        runCurrent()
    }

    @Test
    fun `leaving keeps the analyzer of the next screen`() {
        val engine = FakeCameraEngine(emptyList())
        val old = ScanViewModel(engine).apply { onStart() }
        val new = ScanViewModel(engine).apply { onStart() }
        val expected = engine.analyzer
        old.onStop()
        assertSame(expected, engine.analyzer)
        new.onStop()
        assertNull(engine.analyzer)
    }

    @Test
    fun `code is shown with what it may do`() = runTest {
        val viewModel = viewModel()
        show(viewModel, null)
        assertNull(viewModel.result.value)
        show(viewModel, "https://example.org")
        assertEquals("example.org", (viewModel.result.value as ScanContent.Web).asciiHost)
    }

    @Test
    fun `frames are dropped while one is being read`() = runTest {
        val viewModel = viewModel()
        repeat(5) { viewModel.frame() }
        runCurrent()
        assertEquals(1, decoded)
        viewModel.frame()
        runCurrent()
        assertEquals(2, decoded)
    }

    @Test
    fun `reading pauses while a result is open`() = runTest {
        val viewModel = viewModel()
        show(viewModel, "first")
        show(viewModel, "second")
        assertEquals(1, decoded)
        assertEquals("first", viewModel.result.value?.raw)
    }

    @Test
    fun `closed code stays closed while it is in view`() = runTest {
        val viewModel = viewModel()
        show(viewModel, "code")
        viewModel.onClose()
        repeat(10) {
            advanceTimeBy(1_000)
            show(viewModel, "code")
            assertNull(viewModel.result.value)
        }
        show(viewModel, "other")
        assertEquals("other", viewModel.result.value?.raw)
    }

    @Test
    fun `closed code can be scanned again after looking away`() = runTest {
        val viewModel = viewModel()
        show(viewModel, "code")
        viewModel.onClose()
        advanceTimeBy(3_000)
        show(viewModel, "code")
        assertEquals("code", viewModel.result.value?.raw)
    }
}
