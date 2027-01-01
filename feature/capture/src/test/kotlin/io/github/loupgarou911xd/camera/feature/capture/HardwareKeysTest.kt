// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.feature.capture

import android.view.KeyEvent
import io.github.loupgarou911xd.camera.core.camera.CaptureControls
import io.github.loupgarou911xd.camera.core.camera.CaptureMode
import io.github.loupgarou911xd.camera.core.settings.AppSettings
import io.github.loupgarou911xd.camera.core.settings.VolumeKeyAction
import java.lang.reflect.Proxy
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class HardwareKeysTest {
    private var state = CaptureUiState()
    private var shutter = 0
    private val zoom = mutableListOf<Float>()

    private val unused = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(CaptureActions::class.java)) { _, method, _ ->
        error("${method.name} was not expected")
    } as CaptureActions

    private val actions = object : CaptureActions by unused {
        override fun onShutter() { shutter++ }
        override fun onZoom(zoom: Float) { this@HardwareKeysTest.zoom += zoom }
    }

    /** Presses and releases the key. Returns whether the app used it. */
    private fun HardwareKeys.press(code: Int): Boolean {
        val down = onKey(code, isDown = true, isRepeat = false, state, actions)
        assertEquals(down, onKey(code, isDown = false, isRepeat = false, state, actions))
        return down
    }

    private fun TestScope.passes(ms: Long) {
        advanceTimeBy(ms)
        runCurrent()
    }

    @Test
    fun `one press on a headset works the shutter once no second one can follow`() = runTest {
        val keys = HardwareKeys(backgroundScope)
        assertTrue(keys.press(KeyEvent.KEYCODE_HEADSETHOOK))
        passes(299)
        assertEquals(0, shutter)
        passes(1)
        assertEquals(1, shutter)
        passes(1_000)
        keys.press(KeyEvent.KEYCODE_HEADSETHOOK)
        passes(300)
        assertEquals(2, shutter)
    }

    @Test
    fun `several quick presses do nothing`() = runTest {
        val keys = HardwareKeys(backgroundScope)
        for (presses in 2..3) {
            repeat(presses) {
                assertTrue(keys.press(KeyEvent.KEYCODE_HEADSETHOOK))
                passes(200)
            }
            passes(1_000)
        }
        assertEquals(0, shutter)
    }

    @Test
    fun `holding the headset button counts as one press`() = runTest {
        val keys = HardwareKeys(backgroundScope)
        keys.onKey(KeyEvent.KEYCODE_HEADSETHOOK, isDown = true, isRepeat = false, state, actions)
        repeat(20) {
            passes(50)
            assertTrue(keys.onKey(KeyEvent.KEYCODE_HEADSETHOOK, isDown = true, isRepeat = true, state, actions))
        }
        passes(1_000)
        assertEquals(1, shutter)
    }

    @Test
    fun `the system gets the headset button if it is turned off, and every other one`() = runTest {
        val keys = HardwareKeys(backgroundScope)
        for (code in listOf(KeyEvent.KEYCODE_MEDIA_NEXT, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)) assertFalse(keys.press(code))
        state = CaptureUiState(settings = AppSettings(headsetShutter = false))
        assertFalse(keys.press(KeyEvent.KEYCODE_HEADSETHOOK))
        passes(1_000)
        assertEquals(0, shutter)
    }

    @Test
    fun `volume keys follow their own setting`() = runTest {
        val keys = HardwareKeys(backgroundScope)
        assertTrue(keys.press(KeyEvent.KEYCODE_VOLUME_UP))
        assertTrue(keys.onKey(KeyEvent.KEYCODE_VOLUME_UP, isDown = true, isRepeat = true, state, actions))
        assertEquals(1, shutter)

        state = CaptureUiState(settings = AppSettings(volumeKeys = VolumeKeyAction.ZOOM), controls = CaptureControls(zoom = 2f))
        keys.press(KeyEvent.KEYCODE_VOLUME_UP)
        keys.press(KeyEvent.KEYCODE_VOLUME_DOWN)
        assertTrue("$zoom", zoom.size == 2 && zoom[0] > 2f && zoom[1] < 2f)

        state = CaptureUiState(settings = AppSettings(volumeKeys = VolumeKeyAction.SYSTEM))
        assertFalse(keys.press(KeyEvent.KEYCODE_VOLUME_DOWN))
        assertEquals(1, shutter)
    }

    @Test
    fun `volume keys do not zoom in a panorama`() = runTest {
        val keys = HardwareKeys(backgroundScope)
        state = CaptureUiState(settings = AppSettings(volumeKeys = VolumeKeyAction.ZOOM), mode = CaptureMode.PANORAMA)
        assertTrue("The volume must not change either", keys.press(KeyEvent.KEYCODE_VOLUME_UP))
        assertEquals(emptyList<Float>(), zoom)
    }
}
