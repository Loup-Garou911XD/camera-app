// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.core.imaging

import kotlin.math.abs
import kotlin.math.hypot
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Test

class AlignerTest {
    private val scenes = Scenes()
    private val bases = List(3) { runBlocking { Pyramid.of(scenes.shot(seed = 1L + it)) } }

    /** [noise] chooses other random noise in both shots. */
    private fun align(pose: Pose, noise: Int = 0) =
        runBlocking { Aligner.align(bases[noise], Pyramid.of(scenes.shot(pose, seed = 10L + noise))) }

    private class Point(val x: Double, val y: Double, val error: Double, val difference: Float, val isSky: Boolean) {
        override fun toString() = "(%.0f, %.0f) is off by %.2f, difference %.1f".format(x, y, error, difference)
    }

    /** Points whose surroundings are in both pictures, with the distance from their true shift. */
    private fun points(shifts: TileShifts, pose: Pose): List<Point> = buildList {
        val reach = shifts.tile.toDouble()
        for (row in 0 until shifts.rows) for (column in 0 until shifts.columns) {
            val x = column * reach
            val y = row * reach
            val (toX, toY) = scenes.moved(x, y, pose)
            val inBoth = listOf(x to y, toX to toY).all { (px, py) ->
                px in reach..scenes.width - reach && py in reach..scenes.height - reach
            }
            if (!inBoth) continue
            val i = row * shifts.columns + column
            val error = hypot(shifts.dx[i] - (toX - x), shifts.dy[i] - (toY - y))
            add(Point(x, y, error, shifts.difference[i], x + reach <= scenes.skyWidth && y + reach <= scenes.skyHeight))
        }
    }

    private fun assertAligned(pose: Pose) = bases.indices.forEach { noise ->
        val points = points(align(pose, noise), pose).filter { !it.isSky }
        assertTrue("Too few points for $pose", points.size > 100)
        val bad = points.filter { it.error > 0.5 }.sortedByDescending { it.error }
        assertTrue("$pose: ${bad.size} of ${points.size}: ${bad.take(4)}", bad.isEmpty())
    }

    @Test
    fun `shake is found to half a pixel in spite of noise`() {
        for (shift in listOf(0.0, 0.5, 3.25, 17.0, 60.0)) {
            assertAligned(Pose(shift, 0.0))
            assertAligned(Pose(-shift * 0.6, shift * 0.8))
        }
    }

    @Test
    fun `small rotations are found everywhere`() {
        assertAligned(Pose(degrees = 1.0))
        assertAligned(Pose(5.0, -8.0, degrees = -0.7))
    }

    @Test
    fun `an area without structure moves with its surroundings`() {
        val pose = Pose(17.0, -9.0)
        val sky = points(align(pose), pose).filter { it.isSky }
        assertTrue(sky.size > 10)
        val bad = sky.filter { it.error > 2 }
        assertTrue("${bad.size} of ${sky.size}: ${bad.take(4)}", bad.isEmpty())
    }

    @Test
    fun `what cannot be found is reported as different`() {
        val usual = points(align(Pose(3.0, 2.0)), Pose(3.0, 2.0)).filter { !it.isSky }.map { it.difference }.average()
        val far = Pose(190.0, 0.0)
        val lost = points(align(far), far).filter { !it.isSky && it.error > 2 }
        assertTrue("Too few lost points: ${lost.size}", lost.size > 20)
        val hidden = lost.count { it.difference < usual * 1.3 }
        assertTrue("$hidden of ${lost.size} look fine, usual is $usual", hidden <= lost.size / 20)
        assertTrue(abs(usual) > 1)
    }
}
