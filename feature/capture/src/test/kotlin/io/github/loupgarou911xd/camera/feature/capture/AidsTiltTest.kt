// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.feature.capture

import io.github.loupgarou911xd.camera.core.camera.CaptureMode
import io.github.loupgarou911xd.camera.core.camera.Facing
import io.github.loupgarou911xd.camera.core.camera.FakeCameraEngine
import io.github.loupgarou911xd.camera.core.camera.testLens
import io.github.loupgarou911xd.camera.core.settings.AppSettings
import kotlin.math.cos
import kotlin.math.sin
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class AidsTiltTest {
    private val lens = testLens()
    private val settings = FakeSettings(AppSettings(autoLevel = true))
    private lateinit var context: FakeShotContext

    private fun TestScope.controller(): AidsController {
        context = FakeShotContext(backgroundScope, FakeCameraEngine(listOf(lens)), lens, CaptureMode.PHOTO, settings)
        return AidsController(context).also { runCurrent() }
    }

    /** The phone turned clockwise by [degrees], and pointing down by [pitch]. */
    private fun AidsController.hold(degrees: Double, pitch: Double = 0.0) {
        val along = 9.81 * cos(Math.toRadians(pitch))
        onGravity(
            Gravity(
                x = (-along * sin(Math.toRadians(degrees))).toFloat(),
                y = (along * cos(Math.toRadians(degrees))).toFloat(),
                z = (9.81 * sin(Math.toRadians(pitch))).toFloat(),
            ),
        )
    }

    @Test
    fun `a photo turns back the way the phone was turned`() = runTest {
        val aids = controller()
        for (quarter in listOf(0, 90, 180, 270)) for (tilt in listOf(4.0, -4.0, 14.9, -0.5)) {
            aids.hold(quarter + tilt)
            assertEquals("$quarter $tilt", tilt.toFloat(), aids.tiltForPhoto()!!, 0.02f)
        }
    }

    @Test
    fun `the front camera sees the tilt from the other side`() = runTest {
        val aids = controller()
        context.cameras.update { it.copy(lens = testLens(facing = Facing.FRONT)) }
        aids.hold(4.0)
        assertEquals(-4f, aids.tiltForPhoto()!!, 0.02f)
    }

    @Test
    fun `tiny and large tilts are left alone`() = runTest {
        val aids = controller()
        for (tilt in listOf(0.0, 0.2, -0.2, 15.2, -15.2, 45.0, 130.0)) {
            aids.hold(tilt)
            assertNull("$tilt", aids.tiltForPhoto())
        }
    }

    @Test
    fun `a phone that points up or down has no horizon`() = runTest {
        val aids = controller()
        aids.hold(5.0, pitch = 50.0)
        assertEquals(5f, aids.tiltForPhoto()!!, 0.02f)
        for (pitch in listOf(65.0, -65.0, 90.0)) {
            aids.hold(5.0, pitch)
            assertNull("$pitch", aids.tiltForPhoto())
        }
    }

    @Test
    fun `only photos with the setting on are straightened`() = runTest {
        val aids = controller()
        assertNull("No sensor yet", aids.tiltForPhoto())
        aids.hold(5.0)
        for (mode in CaptureMode.entries) {
            context.cameras.update { it.copy(mode = mode) }
            assertEquals("$mode", mode.takesPhotos, aids.tiltForPhoto() != null)
        }
        context.cameras.update { it.copy(mode = CaptureMode.PRO) }
        settings.settings.value = AppSettings(autoLevel = false)
        runCurrent()
        assertNull(aids.tiltForPhoto())
        settings.settings.value = AppSettings(autoLevel = true)
        runCurrent()
        aids.onGravity(null)
        assertNull("The sensor is off", aids.tiltForPhoto())
    }
}
