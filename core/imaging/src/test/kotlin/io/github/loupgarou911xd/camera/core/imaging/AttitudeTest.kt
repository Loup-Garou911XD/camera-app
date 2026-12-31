// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.core.imaging

import org.junit.Assert.assertEquals
import org.junit.Test

class AttitudeTest {
    @Test
    fun `angles survive the way there and back`() {
        for (yaw in -170..170 step 20) for (pitch in -40..40 step 10) for (hold in 0..270 step 90) for (lean in listOf(-7, 0, 4)) {
            val attitude = Attitude.of(yaw.toFloat(), pitch.toFloat(), (hold + lean).toFloat())
            assertEquals(yaw.toFloat(), attitude.yaw, 0.01f)
            assertEquals(pitch.toFloat(), attitude.pitch, 0.01f)
            assertEquals(0f, turnBetween(attitude.roll, (hold + lean).toFloat()), 0.01f)
        }
    }

    @Test
    fun `directions are what they say`() {
        fun Attitude.ahead() = listOf(matrix[2], matrix[5], matrix[8])
        fun Attitude.up() = listOf(matrix[1], matrix[4], matrix[7])
        fun same(expected: List<Float>, actual: List<Float>) = expected.zip(actual).forEach { (e, a) -> assertEquals(e, a, 1e-5f) }
        same(listOf(1f, 0f, 0f), Attitude.of(yaw = 90f, pitch = 0f, roll = 0f).ahead())
        same(listOf(0f, 1f, 0f), Attitude.of(yaw = 0f, pitch = 90f, roll = 0f).ahead())
        same(listOf(1f, 0f, 0f), Attitude.of(yaw = 0f, pitch = 0f, roll = 90f).up())
    }

    @Test
    fun `leaning the picture adds to its roll only`() {
        val leaned = Attitude.of(30f, 10f, 5f).leaned(90f)
        assertEquals(30f, leaned.yaw, 0.01f)
        assertEquals(10f, leaned.pitch, 0.01f)
        assertEquals(95f, leaned.roll, 0.01f)
    }

    @Test
    fun `turning changes the yaw only`() {
        for (by in listOf(-170f, -20f, 0f, 90f)) {
            val turned = Attitude.of(30f, 10f, 95f).turned(by)
            assertEquals(0f, turnBetween(30 + by, turned.yaw), 0.01f)
            assertEquals(10f, turned.pitch, 0.01f)
            assertEquals(95f, turned.roll, 0.01f)
        }
    }

    @Test
    fun `the shorter way between two directions`() {
        assertEquals(20f, turnBetween(170f, -170f), 0.001f)
        assertEquals(-20f, turnBetween(-170f, 170f), 0.001f)
    }
}
