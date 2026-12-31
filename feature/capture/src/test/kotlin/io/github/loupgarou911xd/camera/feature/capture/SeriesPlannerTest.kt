// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.feature.capture

import io.github.loupgarou911xd.camera.core.camera.ManualExposure
import io.github.loupgarou911xd.camera.core.camera.testLens
import org.junit.Assert.assertEquals
import org.junit.Test

class SeriesPlannerTest {
    /** ISO 100 to 3,200 and 1/10,000 s to 30 s. */
    private val lens = testLens()

    private fun ms(value: Double) = (value * 1_000_000).toLong()

    @Test
    fun `the shutter changes first, from dark to bright`() {
        assertEquals(
            listOf(ManualExposure(100, ms(5.0)), ManualExposure(100, ms(10.0)), ManualExposure(100, ms(20.0))),
            SeriesPlanner.exposure(ManualExposure(100, ms(10.0)), shots = 3, stepStops = 1f, lens),
        )
    }

    @Test
    fun `iso takes over where the shutter reaches its limit`() {
        val slow = SeriesPlanner.exposure(ManualExposure(400, 20_000_000_000), shots = 3, stepStops = 1f, lens)
        assertEquals(
            listOf(
                ManualExposure(400, 10_000_000_000),
                ManualExposure(400, 20_000_000_000),
                ManualExposure(533, 30_000_000_000),
            ),
            slow,
        )
        val fast = SeriesPlanner.exposure(ManualExposure(400, 100_000), shots = 3, stepStops = 1f, lens)
        assertEquals(
            listOf(ManualExposure(200, 100_000), ManualExposure(400, 100_000), ManualExposure(400, 200_000)),
            fast,
        )
    }

    @Test
    fun `shots that the lens cannot take are left out`() {
        val brightest = ManualExposure(3_200, 30_000_000_000)
        assertEquals(
            listOf(ManualExposure(3_200, 7_500_000_000), ManualExposure(3_200, 15_000_000_000), brightest),
            SeriesPlanner.exposure(brightest, shots = 5, stepStops = 1f, lens),
        )
        val fixed = lens.copy(isoMin = 100, isoMax = 100, shutterMinNs = 1_000_000, shutterMaxNs = 1_000_000)
        val only = ManualExposure(100, 1_000_000)
        assertEquals(listOf(only), SeriesPlanner.exposure(only, shots = 7, stepStops = 2f, fixed))
    }

    @Test
    fun `the current exposure is one the lens can take`() {
        // The camera may report more than it accepts, for example by brightening the picture afterwards.
        val shots = SeriesPlanner.exposure(ManualExposure(6_400, ms(10.0)), shots = 3, stepStops = 1f, lens)
        assertEquals(ManualExposure(3_200, ms(10.0)), shots[1])
    }

    @Test
    fun `focus moves in even steps between both ends`() {
        assertEquals(listOf(8f, 6f, 4f, 2f, 0f), SeriesPlanner.focus(near = 8f, far = 0f, shots = 5))
        assertEquals(listOf(8f, 6f, 4f, 2f, 0f), SeriesPlanner.focus(near = 0f, far = 8f, shots = 5))
    }

    @Test
    fun `one distance needs only one photo`() {
        assertEquals(listOf(3f), SeriesPlanner.focus(near = 3f, far = 3f, shots = 5))
    }
}
