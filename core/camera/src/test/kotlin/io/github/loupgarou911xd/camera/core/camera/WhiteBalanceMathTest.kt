// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.core.camera

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WhiteBalanceMathTest {
    // The matrices of the emulator's back camera, which come from a real sensor.
    private val toSensor = listOf(3209, -1655, -502, -1002, 1962, 34, -210, 900, 600).map { it / 1024f }
    private val forward = listOf(446, 394, 146, 227, 734, 62, 24, 90, 730).map { it / 1024f }
    private val calibration = ColorCalibration(6_504, toSensor, forward)

    @Test
    fun `the calibration light gives the inverse of its neutral colour`() {
        val white = listOf(0.9504f, 1f, 1.0888f)
        val neutral = (0..2).map { row -> (0..2).sumOf { (toSensor[row * 3 + it] * white[it]).toDouble() } }
        val gains = WhiteBalanceMath.gains(6_504, calibration)
        for (i in 0..2) assertEquals(neutral[1] / neutral[i], (gains[i] / gains[1]).toDouble(), 0.01 * neutral[1] / neutral[i])
        assertEquals(1f, gains.min(), 0.0001f)
    }

    @Test
    fun `cooler light needs more red and less blue`() {
        val gains = (3_000..8_000 step 250).map { WhiteBalanceMath.gains(it, calibration) }
        gains.zipWithNext { warm, cool ->
            assertTrue("${warm.toList()} then ${cool.toList()}", cool[0] / cool[1] > warm[0] / warm[1])
            assertTrue("${warm.toList()} then ${cool.toList()}", cool[2] / cool[1] < warm[2] / warm[1])
        }
        assertTrue(gains.all { it.min() in 0.9999f..1.0001f })
    }

    @Test
    fun `two calibrations are mixed by temperature`() {
        val other = toSensor.map { it * 2 - it * it }
        val both = ColorCalibration(6_504, toSensor, forward, 2_856, other, forward)
        val warm = WhiteBalanceMath.gains(2_856, both)
        val alone = WhiteBalanceMath.gains(2_856, ColorCalibration(2_856, other, forward))
        for (i in 0..2) assertEquals(alone[i], warm[i], 0.001f)
    }

    @Test
    fun `white stays white in the colour matrix`() {
        val matrix = WhiteBalanceMath.toSrgb(5_000, calibration.copy(forward1 = D50_ROWS))
        for (row in 0..2) assertEquals(1f, (0..2).map { matrix[row * 3 + it] }.sum(), 0.01f)
    }

    private companion object {
        /** Rows that add up to the D50 white point, as every forward matrix must. */
        val D50_ROWS = listOf(0.45f, 0.35f, 0.1642f, 0.25f, 0.70f, 0.05f, 0.02f, 0.08f, 0.7249f)
    }

    @Test
    fun `matrices that say nothing about the sensor are not used`() {
        val nothing = listOf(1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f)
        assertFalse(calibration.copy(toSensor1 = nothing).isUsable)
        assertFalse(calibration.copy(toSensor1 = List(9) { 0f }).isUsable)
        assertTrue(calibration.isUsable)
        // As the OnePlus 10R reports them.
        val phone = ColorCalibration(
            6_504,
            listOf(0.667f, -0.159f, -0.086f, -0.574f, 1.39f, 0.143f, -0.138f, 0.265f, 0.604f),
            listOf(0.673f, 0.195f, 0.096f, 0.276f, 0.818f, -0.094f, 0.022f, -0.232f, 1.036f),
        )
        assertTrue(phone.isUsable)
        val gains = WhiteBalanceMath.gains(6_504, phone)
        assertEquals(listOf(2.6f, 1f, 1.3f), gains.map { Math.round(it * 10) / 10f })
    }
}
