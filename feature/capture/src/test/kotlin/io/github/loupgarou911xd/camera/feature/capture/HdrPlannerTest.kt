// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.feature.capture

import io.github.loupgarou911xd.camera.core.camera.CameraReadings
import io.github.loupgarou911xd.camera.core.camera.Lamps
import io.github.loupgarou911xd.camera.core.camera.ManualExposure
import io.github.loupgarou911xd.camera.core.camera.testLens
import java.nio.ByteBuffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HdrPlannerTest {
    private val second = 1_000_000_000L
    private val lens = testLens().copy(isoMin = 100, isoMax = 3_200, shutterMinNs = second / 8_000, shutterMaxNs = second)

    private fun plan(iso: Int?, shutterNs: Long?, blown: Float?, lamps: Lamps? = null) =
        HdrPlanner.plan(CameraReadings(iso, shutterNs, focusDioptres = 1f, lamps), blown, lens)

    @Test
    fun `more that is blown out means darker and more shots`() {
        val expected = listOf(null to (1 to 4), 0f to (1 to 4), 0.02f to (1 to 4), 0.05f to (2 to 6), 0.1f to (2 to 6), 0.101f to (3 to 8), 1f to (3 to 8))
        for ((blown, stopsAndShots) in expected) {
            val plan = plan(1_600, second / 50, blown)!!
            assertEquals("$blown", stopsAndShots, plan.stops to plan.shots)
        }
    }

    @Test
    fun `iso goes down before the shutter gets shorter`() {
        val all = plan(1_600, second / 50, 0.2f)!!
        assertEquals(200, all.exposure.iso)
        assertEquals(second / 50, all.exposure.shutterNs)
        val both = plan(200, second / 50, 0.2f)!!
        assertEquals(100, both.exposure.iso)
        assertEquals(second / 200, both.exposure.shutterNs)
    }

    @Test
    fun `the exposure adds up`() {
        for (iso in listOf(100, 125, 333, 3_200)) for (shutter in listOf(second / 900, second / 50, second / 10)) {
            for (blown in listOf(0.02f, 0.07f, 0.3f)) {
                val plan = plan(iso, shutter, blown)!!
                val given = plan.exposure.iso.toDouble() * plan.exposure.shutterNs
                val wanted = iso.toDouble() * shutter / (1 shl plan.stops)
                assertEquals("ISO $iso, $shutter ns: $plan", 1.0, given / wanted, 0.01)
                assertTrue(plan.exposure.iso in lens.isoMin..lens.isoMax)
            }
        }
    }

    @Test
    fun `at the shortest shutter there are fewer stops`() {
        val plan = plan(100, second / 2_000, 0.2f)!!
        assertEquals(2 to 6, plan.stops to plan.shots)
        assertEquals(second / 8_000, plan.exposure.shutterNs)
        assertNull(plan(100, second / 8_000, 0.2f))
    }

    /** Automatic exposure may go beyond the sensor's own ISO, which shots alike cannot. */
    @Test
    fun `the shutter never gets longer`() {
        val plan = plan(12_800, second / 15, 0f)!!
        assertEquals(ManualExposure(3_200, second / 15), plan.exposure)
        assertEquals("As dark as the shots really are", 2 to 6, plan.stops to plan.shots)
        assertNull(plan(51_200, second / 15, 0f))
    }

    @Test
    fun `under lamps the shots let in whole pulses`() {
        assertEquals(HdrPlan(ManualExposure(100, second / 100), 8, 3), plan(400, second / 50, 0.2f, Lamps.HZ_50))
        assertEquals(HdrPlan(ManualExposure(100, 8_333_333), 8, 3), plan(400, second / 60, 0.2f, Lamps.HZ_60))
        assertEquals("One stop less", HdrPlan(ManualExposure(100, second / 100), 6, 2), plan(200, second / 50, 0.2f, Lamps.HZ_50))
        assertEquals("Not longer than it was", HdrPlan(ManualExposure(300, second / 100), 8, 3), plan(1_600, second * 3 / 200, 0.2f, Lamps.HZ_50))
        for (lamps in Lamps.entries) {
            assertEquals("Not even one stop", plan(100, second / 100, 0.2f), plan(100, second / 100, 0.2f, lamps))
            assertNull(plan(100, second / 8_000, 0.2f, lamps))
        }
    }

    @Test
    fun `a usual shutter just under whole pulses costs no stop`() {
        assertEquals(HdrPlan(ManualExposure(100, second / 100), 6, 2), plan(400, 9_998_000, 0.07f, Lamps.HZ_50))
        assertEquals(HdrPlan(ManualExposure(100, second / 100), 8, 3), plan(800, 9_998_000, 0.2f, Lamps.HZ_50))
        assertEquals(HdrPlan(ManualExposure(100, 8_333_333), 8, 3), plan(800, 8_331_000, 0.2f, Lamps.HZ_60))
        assertEquals("ISO is not below the lens's", HdrPlan(ManualExposure(100, second / 100), 8, 3), plan(400, 19_850_000, 0.2f, Lamps.HZ_50))
        assertEquals("Beyond the lens's own ISO", HdrPlan(ManualExposure(3_199, second / 100), 6, 2), plan(12_800, 9_998_000, 0f, Lamps.HZ_50))
        val short = lens.copy(shutterMaxNs = 9_998_000)
        val readings = CameraReadings(800, 9_998_000, focusDioptres = 1f)
        assertEquals("The lens cannot", HdrPlanner.plan(readings, 0.2f, short), HdrPlanner.plan(readings.copy(lamps = Lamps.HZ_50), 0.2f, short))
    }

    @Test
    fun `beyond the lens's own iso a usual shutter just above whole pulses loses the little that is over`() {
        for ((usual, whole) in listOf(10_010_000L to second / 100, 20_010_000L to second / 50)) {
            assertEquals(HdrPlan(ManualExposure(3_200, whole), 6, 2), plan(12_800, usual, 0f, Lamps.HZ_50))
            assertEquals("Without lamps", HdrPlan(ManualExposure(3_200, usual), 6, 2), plan(12_800, usual, 0f))
        }
        assertEquals("Too much would be lost", plan(12_800, 10_300_000, 0f), plan(12_800, 10_300_000, 0f, Lamps.HZ_50))
    }

    /** The stops that an ISO of the lens reaches with whole pulses, tried one by one. A hundredth of a pulse may be missing. */
    private fun reachable(iso: Int, shutter: Long, lamps: Lamps, stops: IntRange) = stops.filter { stop ->
        (1..(shutter + lamps.pulseNs / 100) / lamps.pulseNs).any {
            val whole = it * lamps.pulseNs
            val needed = iso.toDouble() * shutter / (1 shl stop)
            needed / 100 >= whole - lamps.pulseNs / 100 && needed / whole <= 3_200
        }
    }

    @Test
    fun `lamps cost no more stops than they must`() {
        for (lamps in Lamps.entries) for ((blown, wanted) in listOf(0.02f to 1, 0.07f to 2, 0.3f to 3)) {
            for (shutter in listOf(2_000, 500, 125, 100, 60, 50, 33, 15, 8).map { second / it }) for (iso in listOf(100, 125, 333, 800, 1_600)) {
                val usual = plan(iso, shutter, blown)!!
                val plan = plan(iso, shutter, blown, lamps)!!
                val where = "$lamps, ISO $iso, $shutter ns: $usual became $plan"
                val most = reachable(iso, shutter, lamps, 1..wanted).maxOrNull()
                if (most == null) {
                    assertEquals("No whole pulse is short enough. $where", usual, plan)
                    continue
                }
                assertEquals(where, most to 2 + 2 * most, plan.stops to plan.shots)
                assertEquals(where, 0L, plan.exposure.shutterNs % lamps.pulseNs)
                assertTrue(where, plan.exposure.shutterNs in lamps.pulseNs..shutter + lamps.pulseNs / 100)
                assertTrue(where, plan.exposure.iso in lens.isoMin..lens.isoMax)
                val given = plan.exposure.iso.toDouble() * plan.exposure.shutterNs
                assertEquals(where, 1.0, given / (iso.toDouble() * shutter / (1 shl most)), 0.006)
            }
        }
    }

    @Test
    fun `beyond the lens's own iso lamps do not make the shots darker than they say`() {
        assertEquals(HdrPlan(ManualExposure(3_200, second / 50), 6, 2), plan(12_800, second / 50, 0f, Lamps.HZ_50))
        // 1/60 s in whole nanoseconds is a little more than two pulses.
        assertEquals(HdrPlan(ManualExposure(3_200, 16_666_666), 6, 2), plan(12_800, 16_666_667, 0f, Lamps.HZ_60))
        // 10 ms would need ISO 4800 for these two stops.
        assertEquals(plan(12_800, second * 3 / 200, 0f), plan(12_800, second * 3 / 200, 0f, Lamps.HZ_50))
        assertEquals(HdrPlan(ManualExposure(2_400, second / 100), 8, 3), plan(12_800, second * 3 / 200, 0.2f, Lamps.HZ_50))
        for (lamps in Lamps.entries) assertNull(plan(51_200, second / 15, 0f, lamps))
    }

    @Test
    fun `without readings there is no plan`() {
        assertNull(plan(null, second / 50, 0.2f))
        assertNull(plan(100, null, 0.2f))
    }

    @Test
    fun `strong contrast needs much that is blown out, or some and very dark parts`() {
        assertTrue(strong(0.02f, 0.15f))
        assertFalse(strong(0.019f, 0.9f))
        assertFalse(strong(0.049f, 0.149f))
        assertTrue(strong(0.05f, 0f))
        // Either of the two has to fall to half before it ends.
        assertTrue(strong(0.0101f, 0.0751f, was = true))
        assertFalse(strong(0.01f, 0.5f, was = true))
        assertFalse(strong(0.025f, 0.075f, was = true))
        assertTrue(strong(0.0251f, 0f, was = true))
    }

    /** Measured in realistic scenes: an alley, a wall in the sun and a street. */
    @Test
    fun `bright windows and skies alone are strong contrast`() {
        assertTrue(strong(0.10f, 0.045f))
        assertTrue(strong(0.22f, 0.07f))
        assertFalse(strong(0.02f, 0.045f))
        assertTrue(strong(0.03f, 0f, was = true))
        assertFalse(strong(0.02f, 0.05f, was = true))
    }

    private fun strong(blown: Float, dark: Float, was: Boolean = false) = HdrPlanner.isStrong(Contrast(blown, dark), was)

    @Test
    fun `contrast counts blown out and very dark pixels`() {
        // Rows are padded with white, which does not belong to the picture.
        val pixels = ByteArray(12 * 10) { i ->
            val x = i % 12
            when {
                x >= 10 -> 255
                x == 0 -> 250
                x == 1 -> 249
                x in 2..4 -> 40
                else -> 41
            }.toByte()
        }
        val contrast = contrast(LumaFrame(10, 10, 12, ByteBuffer.wrap(pixels)))
        assertEquals(0.1f, contrast.blown, 1e-6f)
        assertEquals(0.3f, contrast.dark, 1e-6f)
    }
}
