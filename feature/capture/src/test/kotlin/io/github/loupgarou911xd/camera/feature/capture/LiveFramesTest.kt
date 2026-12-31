// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.feature.capture

import io.github.loupgarou911xd.camera.core.camera.FakeCameraEngine
import io.github.loupgarou911xd.camera.core.camera.testLens
import java.nio.ByteBuffer
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TestTimeSource
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class LiveFramesTest {
    private val engine = FakeCameraEngine(listOf(testLens()))
    private val time = TestTimeSource()
    private val live = LiveFrames(engine, time)

    private fun frame() = LumaFrame(4, 2, 4, ByteBuffer.allocate(8))

    /** A camera with 30 frames a second. */
    private fun TestScope.play(frames: Int, picture: () -> LumaFrame = ::frame) = repeat(frames) {
        live.offer(picture)
        runCurrent()
        time += 33.milliseconds
    }

    @Test
    fun `the analyzer is set for the first and removed after the last`() = runTest {
        assertNull(engine.analyzer)
        val first = backgroundScope.launch { live.watch(66.milliseconds) {} }
        runCurrent()
        val analyzer = assertNotNull(engine.analyzer).let { engine.analyzer }
        val second = backgroundScope.launch { live.watch(500.milliseconds) {} }
        runCurrent()
        assertSame(analyzer, engine.analyzer)
        first.cancel()
        runCurrent()
        assertSame(analyzer, engine.analyzer)
        second.cancel()
        runCurrent()
        assertNull(engine.analyzer)

        backgroundScope.launch { live.watch(500.milliseconds) {} }
        runCurrent()
        assertNotNull(engine.analyzer)
    }

    @Test
    fun `each listener gets its own pace`() = runTest {
        var often = 0
        var seldom = 0
        backgroundScope.launch { live.watch(66.milliseconds) { often++ } }
        backgroundScope.launch { live.watch(500.milliseconds) { seldom++ } }
        runCurrent()
        play(300)
        assertTrue("$often", often in 145..151)
        assertTrue("$seldom", seldom in 18..20)
    }

    @Test
    fun `a slow listener does not hold up another`() = runTest {
        val never = CompletableDeferred<Unit>()
        var slow = 0
        var quick = 0
        backgroundScope.launch { live.watch(66.milliseconds) { slow++; never.await() } }
        backgroundScope.launch { live.watch(66.milliseconds) { quick++ } }
        runCurrent()
        play(30)
        assertEquals(1, slow)
        assertTrue("$quick", quick >= 14)
    }

    @Test
    fun `a frame is copied once and only if somebody is due`() = runTest {
        var copied = 0
        val seen = mutableListOf<LumaFrame>()
        play(3) { error("Nobody listens") }
        repeat(2) { backgroundScope.launch { live.watch(500.milliseconds) { seen += it } } }
        runCurrent()
        play(10) { copied++; frame() }
        assertEquals(1, copied)
        assertEquals(2, seen.size)
        assertSame(seen[0], seen[1])
    }
}
