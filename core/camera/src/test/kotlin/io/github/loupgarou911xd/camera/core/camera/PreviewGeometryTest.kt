// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.core.camera

import org.junit.Assert.assertEquals
import org.junit.Test

class PreviewGeometryTest {
    private val deviceRotations = listOf(0, 90, 180, 270)

    @Test
    fun `back camera output turns with the device`() {
        assertEquals(listOf(90, 180, 270, 0), deviceRotations.map { outputRotation(90, it, Facing.BACK) })
    }

    @Test
    fun `front camera output turns against the device`() {
        assertEquals(listOf(270, 180, 90, 0), deviceRotations.map { outputRotation(270, it, Facing.FRONT) })
    }

    @Test
    fun `centre focus stays in the centre`() {
        val centre = FocusPoint(0.5f, 0.5f)
        for (orientation in deviceRotations) for (mirrored in listOf(false, true)) {
            assertEquals(centre, focusToSensor(centre, orientation, mirrored))
        }
    }

    @Test
    fun `focus point is mapped onto the unrotated sensor`() {
        val point = FocusPoint(0.25f, 0.5f)
        assertEquals(FocusPoint(0.25f, 0.5f), focusToSensor(point, 0, mirrored = false))
        assertEquals(FocusPoint(0.5f, 0.75f), focusToSensor(point, 90, mirrored = false))
        assertEquals(FocusPoint(0.75f, 0.5f), focusToSensor(point, 180, mirrored = false))
        assertEquals(FocusPoint(0.5f, 0.25f), focusToSensor(point, 270, mirrored = false))
    }

    @Test
    fun `mirrored preview is flipped back first`() {
        assertEquals(FocusPoint(0.5f, 0.75f), focusToSensor(FocusPoint(0.25f, 0.5f), 270, mirrored = true))
    }

    @Test
    fun `metering follows the visible part of the sensor`() {
        val sensor = Area(0, 0, 4000, 3000)
        // A 16:9 picture shows the full width and the middle 2250 rows.
        assertEquals(Area(1750, 1250, 2250, 1750), meteringArea(FocusPoint(0.5f, 0.5f), sensor, 16 / 9f))
        assertEquals(Area(0, 375, 250, 625), meteringArea(FocusPoint(0f, 0f), sensor, 16 / 9f))
        assertEquals(Area(3750, 2750, 4000, 3000), meteringArea(FocusPoint(1f, 1f), sensor, 4 / 3f))
    }

    @Test
    fun `metering stays inside a zoomed crop`() {
        val crop = Area(1000, 750, 3000, 2250)
        assertEquals(Area(1000, 750, 1125, 875), meteringArea(FocusPoint(0f, 0f), crop, 4 / 3f))
    }
}
