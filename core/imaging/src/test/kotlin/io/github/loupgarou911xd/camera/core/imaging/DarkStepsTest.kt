// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.core.imaging

import java.util.Random
import kotlin.math.abs
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Test

/** The dark parts of a dark shot have only few of the 256 levels, which must not show after brightening. */
class DarkStepsTest {
    private val room = Room(isSrgb = false)

    /** The largest jump between neighbouring columns of the wall, in levels beyond the wall's own slope. */
    private fun largestStep(stops: Int, shots: Int, noise: Double): Double = runBlocking {
        val hand = Random(5)
        val pictures = List(shots) { i ->
            val moves = if (i == 0) 0.0 else 3.0
            room.shot(stops, noise, seed = 40L + i, dx = hand.nextGaussian() * moves, dy = hand.nextGaussian() * moves)
        }
        val merger = Merger(pictures[0], Pyramid.of(pictures[0]))
        for (picture in pictures.drop(1)) merger.add(picture, Pyramid.of(picture))
        val merged = merger.finish()
        val brightness = Brightness(merged, ToneCurve.gamma(2.2f), (1 shl stops).toFloat())
        val columns = DoubleArray(room.width)
        val argb = IntArray(room.width)
        for (y in room.wallRows) {
            brightness.row(y, argb)
            for (x in columns.indices) columns[x] += (argb[x] shr 8 and 0xFF).toDouble() / room.wallRows.count()
        }
        val slope = 28.0 / room.wall.count()
        (room.wall.first + 8 until room.wall.last - 8).maxOf { abs(columns[it + 1] - columns[it]) - slope }
    }

    @Test
    fun `smooth dark walls show no steps`() {
        val found = listOf(1 to 4, 2 to 6, 3 to 8).flatMap { (stops, shots) ->
            listOf(0.0, 0.5, 2.0).map { noise -> Triple(stops, noise, largestStep(stops, shots, noise)) }
        }
        for ((stops, noise, step) in found) println("$stops stops, noise $noise: largest step %.2f".format(step))
        // No sensor is without any noise. For pictures that a phone has smoothed that much, see AreaBrightnessTest.
        for ((stops, noise, step) in found) if (noise > 0 || stops < 3) assertTrue("$stops stops, noise $noise: $step", step <= 2)
    }
}
