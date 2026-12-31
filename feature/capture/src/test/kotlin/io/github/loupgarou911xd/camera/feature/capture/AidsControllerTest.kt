// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.feature.capture

import android.media.Image
import io.github.loupgarou911xd.camera.core.camera.CaptureMode
import io.github.loupgarou911xd.camera.core.camera.FakeCameraEngine
import io.github.loupgarou911xd.camera.core.camera.SessionConfig
import io.github.loupgarou911xd.camera.core.camera.testLens
import io.github.loupgarou911xd.camera.core.settings.AppSettings
import io.github.loupgarou911xd.camera.core.settings.StillFormat
import java.nio.ByteBuffer
import kotlin.coroutines.CoroutineContext
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TestTimeSource
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class AidsControllerTest {
    private val lens = testLens()
    private val engine = FakeCameraEngine(listOf(lens))
    private val settings = FakeSettings()
    private val time = TestTimeSource()
    private lateinit var context: FakeShotContext

    private suspend fun TestScope.controller(
        on: AppSettings,
        mode: CaptureMode = CaptureMode.PHOTO,
        worker: CoroutineDispatcher = StandardTestDispatcher(testScheduler),
    ): AidsController {
        settings.settings.value = on
        openCamera()
        context = FakeShotContext(backgroundScope, engine, lens, mode, settings, time = time)
        return AidsController(context).also {
            it.background = worker
            runCurrent()
        }
    }

    private suspend fun openCamera(liveFrames: Boolean = true) =
        engine.open(SessionConfig(lens.id, CaptureMode.PHOTO, StillFormat.JPEG, video = null, liveFrames = liveFrames))

    /** Black on the left and white on the right. */
    private fun halves() = LumaFrame(16, 12, 16, ByteBuffer.wrap(ByteArray(16 * 12) { if (it % 16 < 8) 0 else -1 }))

    @Test
    fun `frames are analysed at most 15 times a second`() = runTest {
        val aids = controller(AppSettings(histogram = true))
        var looked = 0
        // A camera with 30 frames a second that is not perfectly regular.
        repeat(300) { number ->
            context.liveFrames.offer { looked++; halves() }
            runCurrent()
            time += (if (number % 2 == 0) 32 else 34).milliseconds
        }
        assertTrue("$looked in 9.9 seconds", looked in 140..150)
    }

    @Test
    fun `frames are dropped while one is in work`() = runTest {
        val work = ArrayDeque<Runnable>()
        val slow = object : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) = work.addLast(block)
        }
        val aids = controller(AppSettings(histogram = true), worker = slow)
        var copied = 0
        repeat(5) {
            context.liveFrames.offer { copied++; halves() }
            runCurrent()
            time += 100.milliseconds
        }
        assertEquals(1, copied)
        assertNull(aids.state.value.histogram)

        work.removeFirst().run()
        runCurrent()
        assertNotNull(aids.state.value.histogram)
        context.liveFrames.offer { copied++; halves() }
        assertEquals(2, copied)
    }

    @Test
    fun `only the chosen aids are worked out`() = runTest {
        val aids = controller(AppSettings(histogram = true))
        fun look(): AidState {
            time += 100.milliseconds
            context.liveFrames.offer(::halves)
            runCurrent()
            return aids.state.value
        }
        assertEquals(96, look().histogram!!.last())
        assertNull(look().marks)

        settings.settings.value = AppSettings(peaking = true)
        runCurrent()
        val edges = look()
        assertNull(edges.histogram)
        val edge = edges.marks!!.pixels[5 * 16 + 8]
        assertTrue(edge != 0)
        assertEquals(0, edges.marks.pixels[5 * 16 + 12])

        settings.settings.value = AppSettings(zebra = true)
        runCurrent()
        val row = look().marks!!.pixels.slice(5 * 16 until 6 * 16)
        assertTrue(row.take(8).all { it == 0 })
        assertTrue("Stripes leave gaps", row.drop(8).any { it == 0 } && row.drop(8).any { it != 0 })
        assertFalse(edge in row)
    }

    @Test
    fun `the analyzer is set only in photo modes with an aid on`() = runTest {
        controller(AppSettings())
        assertNull(engine.analyzer)
        for (on in listOf(AppSettings(histogram = true), AppSettings(peaking = true), AppSettings(zebra = true))) {
            settings.settings.value = on
            runCurrent()
            assertNotNull("$on", engine.analyzer)
            settings.settings.value = AppSettings()
            runCurrent()
            assertNull(engine.analyzer)
        }
        settings.settings.value = AppSettings(zebra = true)
        for (mode in CaptureMode.entries) {
            context.cameras.update { it.copy(mode = mode) }
            runCurrent()
            assertEquals("$mode", mode.takesPhotos, engine.analyzer != null)
        }
        context.cameras.update { it.copy(mode = CaptureMode.PRO, isOpen = false) }
        runCurrent()
        assertNull(engine.analyzer)
    }

    @Test
    fun `scan keeps its own analyzer`() = runTest {
        controller(AppSettings(zebra = true))
        val scan: (Image) -> Unit = {}
        engine.setAnalyzer(scan)
        context.cameras.update { it.copy(mode = CaptureMode.SCAN) }
        runCurrent()
        assertSame(scan, engine.analyzer)
    }

    @Test
    fun `peaking needs a lens that can focus`() = runTest {
        controller(AppSettings(peaking = true))
        context.cameras.update { it.copy(lens = lens.copy(closestFocusDioptres = 0f)) }
        runCurrent()
        assertNull(engine.analyzer)
        settings.settings.value = AppSettings(peaking = true, histogram = true)
        runCurrent()
        assertNotNull(engine.analyzer)
    }

    @Test
    fun `old pictures disappear with the camera`() = runTest {
        val aids = controller(AppSettings(histogram = true, zebra = true))
        context.liveFrames.offer(::halves)
        runCurrent()
        assertNotNull(aids.state.value.marks)
        context.cameras.update { it.copy(isOpen = false) }
        runCurrent()
        assertEquals(AidState(), aids.state.value)
        context.liveFrames.offer { error("Nobody needs this") }
    }

    @Test
    fun `a camera that refuses live frames makes the aids unavailable`() = runTest {
        engine.refusesLiveFrames = true
        val aids = controller(AppSettings(histogram = true))
        assertTrue(aids.state.value.unavailable)

        engine.refusesLiveFrames = false
        openCamera()
        runCurrent()
        assertFalse(aids.state.value.unavailable)

        // Without an aid, frames are missing because nobody asked for them.
        settings.settings.value = AppSettings()
        openCamera(liveFrames = false)
        runCurrent()
        assertFalse(aids.state.value.unavailable)
    }

    @Test
    fun `a closed camera is not blamed for missing frames`() = runTest {
        val aids = controller(AppSettings(histogram = true))
        engine.close()
        runCurrent()
        assertFalse(aids.state.value.unavailable)
    }

    @Test
    fun `choices are remembered`() = runTest {
        val aids = controller(AppSettings())
        aids.onHistogram(true)
        aids.onPeaking(true)
        aids.onZebra(true)
        runCurrent()
        assertEquals(AppSettings(histogram = true, peaking = true, zebra = true), settings.settings.value)
        aids.onPeaking(false)
        runCurrent()
        assertEquals(AppSettings(histogram = true, zebra = true), settings.settings.value)
    }
}
