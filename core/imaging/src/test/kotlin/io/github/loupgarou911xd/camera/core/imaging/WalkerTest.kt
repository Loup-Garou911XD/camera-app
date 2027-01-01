// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.core.imaging

import java.util.Random
import kotlin.math.abs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Somebody walks along with the turn, in front of so little else that nearly only the walker can be recognised. */
class WalkerTest {
    private class Scene(val turns: Turns, val from: Float)

    // The turn begins 25 degrees before the area where there is only sky and wall.
    private val sky = Scene(Turns(), 55f)
    private val faint = Scene(Turns(texture = 0.3, hasPosts = false), -110f)
    private val fainter = Scene(Turns(texture = 0.1, hasPosts = false), -110f)

    /** The walker starts [ahead] degrees from the middle of the first photo and goes [pace] degrees for each. */
    private data class Way(val roll: Float, val direction: Int, val pace: Double, val ahead: Double = 0.0)

    /** Upright and sideways, in both directions and at a slow and a fast pace. */
    private val ways = listOf(0f, 90f).flatMap { roll ->
        listOf(1, -1).flatMap { direction -> listOf(3.0, 6.0).map { Way(roll, direction, it) } }
    }

    /** How far the yaw of each joined photo is off from the one before. The motion data are wrong by up to [most]. */
    private class Joined(val off: List<Float>, val said: List<Float>)

    private suspend fun join(scene: Scene, way: Way, most: Float = 0f, seed: Long = 0): Joined {
        val turns = scene.turns
        val yaws = yaws(if (way.direction > 0) scene.from else 180 - scene.from, way.direction * turns.stepFor(way.roll))
        val random = Random(seed)
        fun wrong() = (random.nextFloat() * 2 - 1) * most
        val said = yaws.map { Attitude.of(it + wrong(), wrong(), way.roll + wrong()) }
        val panorama = Panorama(turns.focalPixels.toFloat(), turns.width, turns.height)
        for ((i, yaw) in yaws.withIndex()) {
            val walker = yaws[0] + way.direction * (way.ahead + i * way.pace)
            val shot = turns.shot(Attitude.of(yaw, 0f, way.roll), noise = 0.15, darkCorners = 0.1, walker = walker)
            if (!panorama.add(shot, said[i])) break
        }
        fun off(now: List<Attitude>) = (1 until panorama.shots).map { i ->
            turnBetween(now[i - 1].yaw, now[i].yaw) - turnBetween(yaws[i - 1], yaws[i])
        }
        return Joined(off(panorama.found), off(said))
    }

    /** Most of a turn waits for one core, so several run at once. */
    private fun <A, T> List<A>.atOnce(what: suspend (Int, A) -> T): List<T> = runBlocking {
        mapIndexed { i, it -> async(Dispatchers.Default) { what(i, it) } }.awaitAll()
    }

    private fun exact(scene: Scene, ways: List<Way> = this.ways) {
        for ((way, joined) in ways.zip(ways.atOnce { _, way -> join(scene, way) })) {
            val off = joined.off
            assertEquals("$way: photos joined", SHOTS - 1, off.size)
            assertTrue("$way: $off", off.all { abs(it) < 0.5f })
            // A wrong focal length puts every photo a little too near or too far.
            assertTrue("$way: the whole turn is off by ${off.sum()}", abs(off.sum()) < 1.5f)
        }
    }

    @Test
    fun `somebody walking along in front of sky and a wall leaves the photos at their places`() = exact(sky)

    @Test
    fun `somebody walking along in front of faint texture leaves the photos at their places`() = exact(faint)

    @Test
    fun `somebody walking along in front of hardly any texture leaves the photos at their places`() = exact(fainter)

    @Test
    fun `somebody walking against the turn does not change the lens`() =
        exact(faint, listOf(Way(roll = 90f, direction = 1, pace = -4.0, ahead = 9.0)))

    @Test
    fun `somebody walking along makes no place worse than what wrong motion data say`() {
        val all = listOf(sky, faint, fainter).flatMap { scene -> ways.map { scene to it } }
        val joined = all.atOnce { i, (scene, way) -> join(scene, way, most = 2f, seed = 2L * i + 1) }
        val joins = joined.sumOf { it.off.size }
        val missing = all.size * (SHOTS - 1) - joins
        val worse = joined.sumOf { turn -> turn.off.zip(turn.said).count { (off, said) -> abs(off) > abs(said) + 0.5f } }
        val report = "$joins joined, $missing missing, $worse worse than the motion data"
        assertTrue(report, missing <= 0.05 * (joins + missing) && worse <= 0.05 * joins)
    }
}
