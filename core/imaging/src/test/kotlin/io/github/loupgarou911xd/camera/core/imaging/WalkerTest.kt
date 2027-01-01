// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.core.imaging

import java.util.Random
import kotlin.math.abs
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Somebody walks along with the turn, in front of so little else that nearly only the walker can be recognised. */
class WalkerTest {
    /** One turn: its [shots], and the true direction of each. */
    private class Turn(val name: String, val turns: Turns, val shots: List<YuvPicture>, val attitudes: List<Attitude>)

    /** Calls [what] upright and sideways, in both directions and at a slow and a fast pace. */
    private fun everyTurn(turns: Turns, from: Float, what: (Turn) -> Unit) {
        for (roll in listOf(0f, 90f)) for (direction in listOf(1, -1)) for (pace in listOf(3.0, 6.0)) {
            val yaws = yaws(if (direction > 0) from else 180 - from, direction * turns.stepFor(roll))
            val attitudes = yaws.map { Attitude.of(it, 0f, roll) }
            val shots = inParallel(SHOTS) {
                turns.shot(attitudes[it], noise = 0.15, darkCorners = 0.1, walker = yaws[0] + direction * it * pace)
            }
            what(Turn("roll $roll, direction $direction, $pace degrees for each photo", turns, shots, attitudes))
        }
    }

    /** How far the yaw between neighbours is off, for as many photos as were joined. */
    private fun Turn.off(said: List<Attitude>): List<Float> {
        val panorama = Panorama(turns.focalPixels.toFloat(), turns.width, turns.height)
        val joined = shots.indices.takeWhile { runBlocking { panorama.add(shots[it], said[it]) } }
        return joined.drop(1).map { i ->
            val step = turnBetween(attitudes[i - 1].yaw, attitudes[i].yaw)
            abs(turnBetween(panorama.found[i - 1].yaw, panorama.found[i].yaw) - step)
        }
    }

    private fun exact(turns: Turns, from: Float) = everyTurn(turns, from) { turn ->
        val off = turn.off(turn.attitudes)
        assertEquals("${turn.name}: photos joined", SHOTS - 1, off.size)
        assertTrue("${turn.name}: $off", off.max() < 0.5f)
    }

    // The turn begins 25 degrees before the area where there is only sky and wall.
    @Test
    fun `somebody walking along in front of sky and a wall leaves the photos at their places`() = exact(Turns(), 55f)

    @Test
    fun `somebody walking along in front of faint texture leaves the photos at their places`() =
        exact(Turns(texture = 0.3, hasPosts = false), -110f)

    @Test
    fun `somebody walking along in front of hardly any texture leaves the photos at their places`() =
        exact(Turns(texture = 0.1, hasPosts = false), -110f)

    @Test
    fun `somebody walking along makes no place worse than what wrong motion data say`() {
        val errors = listOf(1f, 2f)
        val joins = IntArray(errors.size)
        val missing = IntArray(errors.size)
        val worse = IntArray(errors.size)
        var seed = 0L
        for ((turns, from) in listOf(
            Turns() to 55f,
            Turns(texture = 0.3, hasPosts = false) to -110f,
            Turns(texture = 0.1, hasPosts = false) to -110f,
        )) {
            everyTurn(turns, from) { turn ->
                for ((e, most) in errors.withIndex()) {
                    val random = Random(seed++)
                    fun wrong() = (random.nextFloat() * 2 - 1) * most
                    val said = turn.attitudes.map { Attitude.of(it.yaw + wrong(), it.pitch + wrong(), it.roll + wrong()) }
                    val off = turn.off(said)
                    joins[e] += off.size
                    missing[e] += SHOTS - 1 - off.size
                    for ((i, place) in off.withIndex()) {
                        val step = turnBetween(turn.attitudes[i].yaw, turn.attitudes[i + 1].yaw)
                        if (place > abs(turnBetween(said[i].yaw, said[i + 1].yaw) - step) + 0.5f) worse[e]++
                    }
                }
            }
        }
        for ((e, most) in errors.withIndex()) {
            val report = "Off by $most: ${joins[e]} joined, ${missing[e]} missing, ${worse[e]} worse than the motion data"
            assertTrue(report, missing[e] <= 0.05 * (joins[e] + missing[e]) && worse[e] <= 0.05 * joins[e])
        }
    }
}
