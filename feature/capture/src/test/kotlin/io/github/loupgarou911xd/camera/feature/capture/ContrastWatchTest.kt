// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.feature.capture

import io.github.loupgarou911xd.camera.core.camera.CaptureMode
import io.github.loupgarou911xd.camera.core.camera.FakeCameraEngine
import io.github.loupgarou911xd.camera.core.camera.FlashMode
import io.github.loupgarou911xd.camera.core.camera.SessionConfig
import io.github.loupgarou911xd.camera.core.camera.testLens
import io.github.loupgarou911xd.camera.core.settings.AppSettings
import io.github.loupgarou911xd.camera.core.settings.MergeChoice
import io.github.loupgarou911xd.camera.core.settings.StillFormat
import java.nio.ByteBuffer
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TestTimeSource
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ContrastWatchTest {
    private val lens = testLens()
    private val engine = FakeCameraEngine(listOf(lens))
    private val settings = FakeSettings()
    private val time = TestTimeSource()
    private lateinit var context: FakeShotContext

    private suspend fun TestScope.watch(): ContrastWatch {
        engine.open(SessionConfig(lens.id, CaptureMode.PHOTO, StillFormat.JPEG, video = null, liveFrames = true))
        context = FakeShotContext(backgroundScope, engine, lens, CaptureMode.PHOTO, settings, time = time)
        return ContrastWatch(context, time).also {
            it.background = StandardTestDispatcher(testScheduler)
            runCurrent()
        }
    }

    /** A tenth is blown out and the rest is very dark, or all of it is grey. */
    private fun picture(isStrong: Boolean) =
        LumaFrame(10, 10, 10, ByteBuffer.wrap(ByteArray(100) { if (!isStrong) 120 else if (it % 10 == 0) -1 else 10 }))

    private var copied = 0

    /** Plays 10 frames a second. */
    private fun TestScope.play(millis: Int, isStrong: Boolean) = repeat(millis / 100) {
        context.liveFrames.offer { copied++; picture(isStrong) }
        runCurrent()
        time += 100.milliseconds
    }

    @Test
    fun `strong contrast has to last a second`() = runTest {
        val watch = watch()
        play(1_000, isStrong = true)
        assertFalse(watch.isStrong.value)
        play(100, isStrong = true)
        assertTrue(watch.isStrong.value)
        assertEquals(Contrast(0.1f, 0.9f), watch.newest)
    }

    @Test
    fun `flicker changes nothing`() = runTest {
        val watch = watch()
        repeat(20) {
            play(500, isStrong = true)
            play(500, isStrong = false)
            assertFalse(watch.isStrong.value)
        }
    }

    @Test
    fun `readings around the limit of the blown out share do not flip it`() = runTest {
        val watch = watch()
        var changes = 0
        var was = false
        repeat(600) {
            // A new share every two seconds, long enough to count.
            val blown = if (it / 20 % 2 == 0) 4 else 6
            context.liveFrames.offer { LumaFrame(10, 10, 10, ByteBuffer.wrap(ByteArray(100) { i -> if (i < blown) -1 else 120 })) }
            runCurrent()
            time += 100.milliseconds
            if (watch.isStrong.value != was) changes++
            was = watch.isStrong.value
        }
        assertEquals(1, changes)
    }

    @Test
    fun `the next change waits five seconds`() = runTest {
        val watch = watch()
        play(1_100, isStrong = true)
        assertTrue(watch.isStrong.value)
        play(4_800, isStrong = false)
        assertTrue(watch.isStrong.value)
        play(700, isStrong = false)
        assertFalse(watch.isStrong.value)
    }

    @Test
    fun `it looks at most twice a second`() = runTest {
        watch()
        play(10_000, isStrong = false)
        assertTrue("$copied", copied in 18..20)
    }

    @Test
    fun `it looks only while HDR could be chosen`() = runTest {
        val watch = watch()
        assertNotNull(engine.analyzer)
        for (choice in listOf(MergeChoice.NIGHT, MergeChoice.OFF)) {
            settings.settings.value = AppSettings(merge = choice)
            runCurrent()
            assertNull("$choice", engine.analyzer)
        }
        // By hand it still has to know how dark the shots should be.
        settings.settings.value = AppSettings(merge = MergeChoice.HDR)
        runCurrent()
        assertNotNull(engine.analyzer)
        settings.settings.value = AppSettings()
        val usual = context.cameras.value
        val others = listOf(
            usual.copy(mode = CaptureMode.PRO),
            usual.copy(isForOtherApp = true),
            usual.copy(isOpen = false),
            usual.copy(lens = lens.copy(manualSensor = false)),
            usual.copy(controls = usual.controls.copy(flash = FlashMode.ON)),
            usual.copy(controls = usual.controls.copy(flash = FlashMode.TORCH)),
        )
        for (other in others) {
            context.cameras.value = usual
            play(1_100, isStrong = true)
            assertNotNull(engine.analyzer)
            context.cameras.value = other
            runCurrent()
            assertNull("$other", engine.analyzer)
        }
        assertNotNull(watch)
    }

    @Test
    fun `what was seen is forgotten with the mode but not when the camera restarts`() = runTest {
        val watch = watch()
        play(1_100, isStrong = true)
        context.cameras.update { it.copy(isOpen = false) }
        runCurrent()
        assertTrue(watch.isStrong.value)
        assertNotNull(watch.newest)
        context.cameras.update { it.copy(isOpen = true) }
        runCurrent()
        assertTrue(watch.isStrong.value)
        context.cameras.update { it.copy(mode = CaptureMode.VIDEO) }
        runCurrent()
        assertFalse(watch.isStrong.value)
        assertNull(watch.newest)
    }

    /** Otherwise HDR could never end, or the camera would restart again and again. */
    @Test
    fun `a camera that is blind once HDR is on goes back for good`() = runTest {
        val watch = watch()
        play(1_100, isStrong = true)
        assertTrue(watch.isStrong.value)
        engine.refusesLiveFrames = true
        reopen()
        assertTrue("Missing for a moment while the camera restarts", watch.isStrong.value)
        advanceTimeBy(501.milliseconds)
        assertFalse(watch.isStrong.value)
        engine.refusesLiveFrames = false
        reopen()
        play(10_000, isStrong = true)
        assertFalse(watch.isStrong.value)
    }

    private suspend fun TestScope.reopen() {
        context.cameras.update { it.copy(isOpen = false) }
        runCurrent()
        engine.open(SessionConfig(lens.id, CaptureMode.PHOTO, StillFormat.JPEG, video = null, liveFrames = true))
        context.cameras.update { it.copy(isOpen = true) }
        runCurrent()
    }
}
