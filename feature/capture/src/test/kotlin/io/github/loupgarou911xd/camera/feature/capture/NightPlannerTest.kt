// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.feature.capture

import io.github.loupgarou911xd.camera.core.camera.CameraReadings
import io.github.loupgarou911xd.camera.core.camera.testLens
import kotlin.math.pow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NightPlannerTest {
    private val second = 1_000_000_000L
    private val lens = testLens()
    private val small = lens.copy(isoMin = 100, isoMax = 800, shutterMaxNs = second / 30)

    private fun readings(iso: Int, shutterNs: Long) = CameraReadings(iso, shutterNs, focusDioptres = 1f)

    /** So many stops darker than the limit, as an automatic camera would show it. */
    private fun darker(stops: Double) = readings(3_200, (second / 64 * 2.0.pow(stops)).toLong())

    @Test
    fun `dark is what needs more than ISO 800 at a sixteenth`() {
        for ((iso, shutter) in listOf(800 to second / 16, 1_600 to second / 32, 400 to second / 8)) {
            assertFalse(NightPlanner.isDark(readings(iso, shutter * 9 / 10), wasDark = false))
            assertTrue(NightPlanner.isDark(readings(iso, shutter * 11 / 10), wasDark = false))
            // It has to get twice as bright before the moon goes out again.
            assertTrue(NightPlanner.isDark(readings(iso, shutter * 6 / 10), wasDark = true))
            assertFalse(NightPlanner.isDark(readings(iso, shutter * 4 / 10), wasDark = true))
        }
        assertFalse(NightPlanner.isDark(CameraReadings(null, null, null), wasDark = true))
    }

    @Test
    fun `every plan keeps the limits of time and lens`() {
        for (candidate in listOf(lens, small)) for (isStill in listOf(false, true)) for (stops in -2..6) {
            val plan = NightPlanner.plan(darker(stops.toDouble()), isStill, candidate)!!
            val where = "$stops stops, still $isStill, up to ISO ${candidate.isoMax}: $plan"
            assertTrue(where, plan.shots in 6..15)
            assertTrue(where, plan.exposure.iso in candidate.isoMin..candidate.isoMax)
            assertTrue(where, plan.exposure.shutterNs <= minOf(candidate.shutterMaxNs, if (isStill) second else second / 15))
            assertTrue(where, plan.exposure.shutterNs * plan.shots <= (if (isStill) 10 else 6) * second)
            assertTrue(where, plan.gain in 1f..(if (isStill) 4f else 12f))
        }
    }

    @Test
    fun `light missing in the hand is made up for`() {
        val camera = lens.copy(isoMax = 1_600)
        for (shutter in listOf(second / 15, second / 8, second / 4, second / 3)) {
            val plan = NightPlanner.plan(readings(1_600, shutter), isStill = false, camera)!!
            val given = plan.exposure.iso.toDouble() * plan.exposure.shutterNs * plan.gain
            assertTrue("$shutter: $plan", given >= 1_600.0 * shutter * 0.999)
        }
        assertEquals(9f, NightPlanner.plan(readings(1_600, second * 3 / 10), isStill = false, camera)!!.gain, 0.1f)
    }

    @Test
    fun `darker scenes never get less`() {
        for (candidate in listOf(lens, small)) for (isStill in listOf(false, true)) {
            val plans = (0..12).map { NightPlanner.plan(darker(it / 2.0), isStill, candidate)!! }
            plans.zipWithNext { a, b ->
                assertTrue("$a then $b", b.shots >= a.shots && b.gain >= a.gain - 0.01f)
                assertTrue("$a then $b", b.exposure.iso * b.exposure.shutterNs >= a.exposure.iso * a.exposure.shutterNs)
            }
            assertEquals(6, plans.first().shots)
            assertTrue(plans.last().shots >= 10)
        }
    }

    @Test
    fun `a phone lying still uses longer shots and less ISO`() {
        val held = NightPlanner.plan(darker(2.0), isStill = false, lens)!!
        val still = NightPlanner.plan(darker(2.0), isStill = true, lens)!!
        assertTrue(still.exposure.iso < held.exposure.iso && still.exposure.shutterNs > held.exposure.shutterNs)
    }

    @Test
    fun `the photo gets as bright as the camera wanted, and a little more in deep darkness`() {
        fun light(plan: NightPlan) = plan.exposure.iso.toDouble() * plan.exposure.shutterNs / second * plan.gain
        val atLimit = NightPlanner.plan(darker(0.0), isStill = false, lens)!!
        assertEquals(50.0, light(atLimit), 3.0)
        val deep = NightPlanner.plan(darker(3.0), isStill = true, lens)!!
        assertEquals(800.0, light(deep), 50.0)
    }

    @Test
    fun `without knowing the light there is no plan`() {
        assertEquals(null, NightPlanner.plan(CameraReadings(400, null, null), isStill = false, lens))
    }

    private fun steadiness(vararg turns: Pair<Double, Float>) = Steadiness().apply {
        for ((seconds, speed) in turns) add(speed, 0f, 0f, (seconds * second).toLong())
    }

    private fun calm(from: Double, to: Double) = generateSequence(from) { it + 0.02 }.takeWhile { it <= to }.map { it to 0.01f }.toList()

    @Test
    fun `half a second of calm counts as still`() {
        assertTrue(steadiness(*calm(1.0, 1.6).toTypedArray()).isStill((1.61 * second).toLong()))
        assertFalse("Too short", steadiness(*calm(1.0, 1.2).toTypedArray()).isStill((1.21 * second).toLong()))
        val jolt = calm(1.0, 1.4) + (1.41 to 0.4f) + calm(1.42, 1.6)
        assertFalse("A jolt", steadiness(*jolt.toTypedArray()).isStill((1.61 * second).toLong()))
        assertFalse("No sensor", Steadiness().isStill(second))
        assertFalse("The sensor went silent", steadiness(*calm(1.0, 1.6).toTypedArray()).isStill(3 * second))
    }

    @Test
    fun `pictures may be brightened further only in deep darkness, most of all lying still`() {
        for (candidate in listOf(lens, small)) {
            val held = NightPlanner.plan(darker(4.0), isStill = false, candidate)!!
            val still = NightPlanner.plan(darker(4.0), isStill = true, candidate)!!
            assertEquals(12f, held.mostGain, 0.1f)
            assertEquals(28f, still.mostGain, 0.1f)
            for (isStill in listOf(false, true)) {
                val atLimit = NightPlanner.plan(darker(0.0), isStill, candidate)!!
                assertEquals(atLimit.gain, atLimit.mostGain, 0.01f)
                for (stops in -2..6) {
                    NightPlanner.plan(darker(stops.toDouble()), isStill, candidate)!!.let { assertTrue("$it", it.mostGain >= it.gain) }
                }
            }
        }
    }
}
