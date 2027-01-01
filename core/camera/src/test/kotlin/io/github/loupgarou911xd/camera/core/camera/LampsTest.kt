// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.core.camera

import android.hardware.camera2.CaptureResult
import kotlin.math.PI
import kotlin.math.cos
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LampsTest {
    private val second = 1_000_000_000L

    @Test
    fun `the shutter stays open for whole pulses`() {
        assertEquals(60_000_000, Lamps.HZ_50.longestWithin(second / 15))
        assertEquals(8 * Lamps.HZ_60.pulseNs, Lamps.HZ_60.longestWithin(second / 15))
        assertEquals(100 * Lamps.HZ_50.pulseNs, Lamps.HZ_50.longestWithin(second))
        assertEquals(120 * Lamps.HZ_60.pulseNs, Lamps.HZ_60.longestWithin(second))
        assertEquals(10_000_000, Lamps.HZ_50.longestWithin(10_000_000))
    }

    @Test
    fun `less than one pulse stays as it is`() {
        for (lamps in Lamps.entries) assertEquals(5_000_000, lamps.longestWithin(5_000_000))
    }

    @Test
    fun `without lamps every time will do`() {
        val none: Lamps? = null
        for (shutter in listOf(5_000_000, second / 15, second)) assertEquals(shutter, none.longestWithin(shutter))
    }

    @Test
    fun `the camera tells which lamps it sees`() {
        assertEquals(Lamps.HZ_50, lampsOf(CaptureResult.STATISTICS_SCENE_FLICKER_50HZ))
        assertEquals(Lamps.HZ_60, lampsOf(CaptureResult.STATISTICS_SCENE_FLICKER_60HZ))
        assertNull(lampsOf(CaptureResult.STATISTICS_SCENE_FLICKER_NONE))
        assertNull(lampsOf(null))
    }

    /** From the mains themselves, not from [Lamps]: 50 and 60 periods a second with two pulses each. */
    private val pulses = mapOf(Lamps.HZ_50 to 1e9 / (2 * 50), Lamps.HZ_60 to 1e9 / (2 * 60))

    /** What one line of the picture sees on average while its shutter is open. */
    private fun line(pulseNs: Double, startNs: Long, shutterNs: Long): Double {
        val steps = 2_000
        return (0 until steps).sumOf { step ->
            val at = startNs + shutterNs * (step + 0.5) / steps
            1 - cos(2 * PI * at / pulseNs)
        } / steps
    }

    /** How much darker the darkest line of a series is than the brightest. The shots start anywhere in a pulse. */
    private fun bands(pulseNs: Double, shutterNs: Long): Double {
        val lines = (0 until 4).flatMap { shot ->
            (0 until 300).map { line(pulseNs, shot * 73_700_000L + it * 100_000L, shutterNs) }
        }
        return 1 - lines.min() / lines.max()
    }

    @Test
    fun `whole pulses leave no bands in a series`() {
        assertEquals(Lamps.entries.toSet(), pulses.keys)
        for ((lamps, pulseNs) in pulses) {
            val short = bands(pulseNs, second / 200)
            assertTrue("$lamps at 1/200 s: $short", short > 0.5)
            // No whole number of pulses for either kind of lamps.
            val wanted = second / 23
            val between = bands(pulseNs, wanted)
            assertTrue("$lamps at 1/23 s: $between", between > 0.05)
            val whole = bands(pulseNs, lamps.longestWithin(wanted))
            assertTrue("$lamps in whole pulses: $whole", whole < 0.01)
        }
    }
}
