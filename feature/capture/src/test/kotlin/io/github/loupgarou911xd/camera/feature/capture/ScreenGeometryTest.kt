// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.feature.capture

import io.github.loupgarou911xd.camera.core.camera.FocusPoint
import io.github.loupgarou911xd.camera.core.camera.focusToSensor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ScreenGeometryTest {
    private val point = FocusPoint(0.25f, 0.375f)

    @Test
    fun `tap maps to the same sensor point however the screen is turned`() {
        // The picture on screen is turned by the sensor's angle minus the display's.
        for (display in listOf(0, 90, 180, 270)) {
            val shown = (90 - display + 360) % 360
            assertEquals(
                "display $display",
                focusToSensor(point, shown, mirrored = false),
                focusToSensor(toNaturalPosition(point, display), 90, mirrored = false),
            )
        }
    }

    @Test
    fun `small tilts do not change the quarter turn`() {
        assertEquals(0, quarterTurn(50, previous = 0))
        assertEquals(0, quarterTurn(310, previous = 0))
        assertEquals(90, quarterTurn(40, previous = 90))
    }

    @Test
    fun `clear turns change it`() {
        assertEquals(90, quarterTurn(75, previous = 0))
        assertEquals(270, quarterTurn(280, previous = 0))
        assertEquals(0, quarterTurn(350, previous = 90))
        assertEquals(180, quarterTurn(170, previous = 90))
    }

    @Test
    fun `horizon follows gravity in every screen position`() {
        assertEquals(0f, horizonTilt(0f, 9.8f, displayDegrees = 0)!!, 0.01f)
        assertEquals(0f, horizonTilt(9.8f, 0f, displayDegrees = 90)!!, 0.01f)
        assertEquals(0f, horizonTilt(0f, -9.8f, displayDegrees = 180)!!, 0.01f)
        assertEquals(0f, horizonTilt(-9.8f, 0f, displayDegrees = 270)!!, 0.01f)
        assertEquals(45f, horizonTilt(5f, 5f, displayDegrees = 0)!!, 0.01f)
        assertEquals(-45f, horizonTilt(-5f, 5f, displayDegrees = 0)!!, 0.01f)
    }

    @Test
    fun `phone lying flat has no horizon`() {
        assertNull(horizonTilt(0.5f, 0.5f, displayDegrees = 0))
    }
}
