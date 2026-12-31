// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.feature.capture

import io.github.loupgarou911xd.camera.core.camera.CameraReadings
import io.github.loupgarou911xd.camera.core.camera.CaptureControls
import io.github.loupgarou911xd.camera.core.camera.CaptureMode
import io.github.loupgarou911xd.camera.core.camera.FakeCameraEngine
import io.github.loupgarou911xd.camera.core.camera.FlashMode
import io.github.loupgarou911xd.camera.core.camera.LensCapabilities
import io.github.loupgarou911xd.camera.core.camera.ManualControls
import io.github.loupgarou911xd.camera.core.camera.ManualExposure
import io.github.loupgarou911xd.camera.core.camera.WhiteBalance
import io.github.loupgarou911xd.camera.core.camera.testLens
import io.github.loupgarou911xd.camera.core.settings.AppSettings
import io.github.loupgarou911xd.camera.core.settings.RawChoice
import java.util.Locale
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ProControllerTest {
    private lateinit var context: FakeShotContext
    private lateinit var pro: ProController

    private val manual get() = context.camera.controls.manual

    private fun TestScope.start(lens: LensCapabilities = testLens(), readings: CameraReadings? = null) {
        val engine = FakeCameraEngine(listOf(lens))
        engine.readings.value = readings
        context = FakeShotContext(backgroundScope, engine)
        pro = ProController(context)
        runCurrent()
    }

    private fun TestScope.choose(tab: ProTab) {
        pro.onTab(tab)
        runCurrent()
        assertEquals(tab, pro.state.value.tab)
    }

    @Test
    fun `the panel opens and closes`() = runTest {
        start()
        assertFalse(pro.state.value.open)
        pro.onOpen(true)
        runCurrent()
        assertTrue(pro.state.value.open)
        pro.onOpen(false)
        runCurrent()
        assertFalse(pro.state.value.open)
    }

    @Test
    fun `changing ISO takes over the shutter time in use`() = runTest {
        start(readings = CameraReadings(iso = 210, shutterNs = 8_100_000, focusDioptres = null))
        choose(ProTab.ISO)
        pro.onStep(1)
        assertEquals(ManualExposure(250, 8_000_000), manual.exposure)
        pro.onStep(-2)
        assertEquals(ManualExposure(160, 8_000_000), manual.exposure)
    }

    @Test
    fun `changing the shutter time takes over the ISO in use`() = runTest {
        start(readings = CameraReadings(iso = 210, shutterNs = 8_100_000, focusDioptres = null))
        choose(ProTab.SHUTTER)
        pro.onStep(1)
        assertEquals(ManualExposure(200, 10_000_000), manual.exposure)
    }

    @Test
    fun `auto clears both`() = runTest {
        for (tab in listOf(ProTab.ISO, ProTab.SHUTTER)) {
            start()
            choose(tab)
            pro.onStep(1)
            assertTrue(manual.exposure != null)
            pro.onAuto()
            assertNull(manual.exposure)
        }
    }

    @Test
    fun `without readings the start is ISO 100 and a 60th of a second`() = runTest {
        start()
        choose(ProTab.ISO)
        pro.onSlide(0f)
        assertEquals(ManualExposure(100, 16_666_667), manual.exposure)

        start(testLens().copy(isoMin = 200, shutterMaxNs = 10_000_000))
        choose(ProTab.ISO)
        pro.onStep(0)
        assertEquals(ManualExposure(200, 10_000_000), manual.exposure)
    }

    @Test
    fun `the dial stops at the ends of the lens`() = runTest {
        start()
        choose(ProTab.SHUTTER)
        pro.onSlide(1f)
        pro.onStep(1)
        assertEquals(30_000_000_000, manual.exposure?.shutterNs)
        pro.onSlide(0f)
        pro.onStep(-1)
        assertEquals(100_000L, manual.exposure?.shutterNs)
    }

    @Test
    fun `brightness is offered only while exposure is automatic`() = runTest {
        start()
        assertEquals(ProTab.entries, pro.state.value.tabs)
        choose(ProTab.BRIGHTNESS)
        pro.onStep(2)
        assertEquals(2, context.camera.controls.evIndex)
        pro.onAuto()
        assertEquals(0, context.camera.controls.evIndex)

        context.setControls { copy(manual = ManualControls(ManualExposure(100, 1_000_000))) }
        runCurrent()
        assertEquals(ProTab.entries - ProTab.BRIGHTNESS, pro.state.value.tabs)
        assertEquals(ProTab.ISO, pro.state.value.tab)
    }

    @Test
    fun `focus is not offered on fixed focus`() = runTest {
        start(testLens().copy(closestFocusDioptres = 0f))
        assertFalse(ProTab.FOCUS in pro.state.value.tabs)
    }

    @Test
    fun `automatic flash ends when exposure becomes manual`() = runTest {
        start()
        for ((before, after) in listOf(FlashMode.AUTO to FlashMode.OFF, FlashMode.TORCH to FlashMode.TORCH)) {
            context.setControls { copy(flash = before, manual = ManualControls()) }
            choose(ProTab.ISO)
            pro.onStep(1)
            runCurrent()
            assertEquals(after, context.camera.controls.flash)
        }
    }

    @Test
    fun `automatic flash chosen in photo mode ends in pro`() = runTest {
        start()
        val manual = ManualControls(ManualExposure(100, 1_000_000))
        context.cameras.update {
            it.copy(mode = CaptureMode.PHOTO, controls = it.controls.copy(flash = FlashMode.AUTO, manual = manual))
        }
        runCurrent()
        assertEquals(FlashMode.AUTO, context.camera.controls.flash)
        context.cameras.update { it.copy(mode = CaptureMode.PRO) }
        runCurrent()
        assertEquals(FlashMode.OFF, context.camera.controls.flash)
    }

    @Test
    fun `focus moves evenly in dioptres from near to far`() = runTest {
        start()
        choose(ProTab.FOCUS)
        assertNull(pro.state.value.focusPosition)
        for ((position, dioptres) in listOf(0f to 10f, 0.25f to 7.5f, 0.5f to 5f, 1f to 0f)) {
            pro.onSlide(position)
            runCurrent()
            assertEquals(dioptres, manual.focusDioptres!!, 0.001f)
            assertEquals(position, pro.state.value.focusPosition!!, 0.001f)
        }
        pro.onStep(-1)
        assertEquals(0.2f, manual.focusDioptres!!, 0.001f)
        pro.onAuto()
        assertNull(manual.focusDioptres)
    }

    @Test
    fun `focus starts where the camera is`() = runTest {
        start(readings = CameraReadings(null, null, focusDioptres = 5f))
        choose(ProTab.FOCUS)
        pro.onStep(1)
        assertEquals(4.8f, manual.focusDioptres!!, 0.001f)
    }

    @Test
    fun `white balance is chosen or set as a temperature`() = runTest {
        start()
        choose(ProTab.WHITE_BALANCE)
        pro.onWhiteBalance(WhiteBalance.Preset(5))
        assertEquals(WhiteBalance.Preset(5), manual.whiteBalance)
        pro.onSlide(0.5f)
        assertEquals(WhiteBalance.Temperature(6_000), manual.whiteBalance)
        pro.onStep(1)
        assertEquals(WhiteBalance.Temperature(6_100), manual.whiteBalance)
        pro.onSlide(1f)
        pro.onStep(1)
        assertEquals(WhiteBalance.Temperature(10_000), manual.whiteBalance)
        pro.onAuto()
        assertEquals(WhiteBalance.Auto, manual.whiteBalance)
    }

    @Test
    fun `the temperature dial needs support from the lens`() {
        val controls = CaptureControls()
        assertTrue(dialFor(ProTab.WHITE_BALANCE, testLens(), controls, null) != null)
        assertNull(dialFor(ProTab.WHITE_BALANCE, testLens().copy(canSetTemperature = false), controls, null))
    }

    @Test
    fun `the RAW choice and its explanation are remembered`() = runTest {
        start()
        pro.onRaw(RawChoice.WITH_PHOTO)
        runCurrent()
        assertEquals(AppSettings(raw = RawChoice.WITH_PHOTO), context.settings.settings.value)
        pro.onRawExplained()
        runCurrent()
        assertTrue(context.settings.settings.value.rawExplained)
    }

    @Test
    fun `shutter times are written the usual way`() {
        val expected = mapOf(
            100_000L to "1/10000",
            16_666_667L to "1/60",
            250_000_000L to "1/4",
            312_500_000L to "0.3 s",
            500_000_000L to "0.5 s",
            1_000_000_000L to "1 s",
            2_500_000_000L to "2.5 s",
            32_000_000_000L to "32 s",
        )
        assertEquals(expected, expected.mapValues { shutterLabel(it.key, Locale.US) })
        assertEquals("0,5 s", shutterLabel(500_000_000, Locale.GERMANY))
    }
}
