// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.core.imaging

import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class JoinerTest {
    /** A bright level line on uneven ground, so close that the piece shows all of it [LOWER] rows further down. */
    private fun level(column: Int, row: Int, lower: Int): Int {
        val y = row - lower
        if (y in LINE - 3..LINE + 3) return 230
        return (100 + 25 * sin(column / 9.0) * sin(y / 11.0) + 20 * sin(column / 23.0 + y / 17.0)).toInt()
    }

    private fun piece(left: Int, lower: Int, share: Double = 1.0) = Piece(
        left,
        Luma(WIDTH, HEIGHT, ByteArray(WIDTH * HEIGHT) { (level(left + it % WIDTH, it / WIDTH, lower) * share).roundToInt().toByte() }),
        ByteArray(WIDTH / 2 * (HEIGHT / 2)) { 120 },
        ByteArray(WIDTH / 2 * (HEIGHT / 2)) { 120 },
        ByteArray(WIDTH * HEIGHT) { 1 },
    )

    private fun joined(direction: Int, lower: Int, share: Double = 1.0): Canvas {
        val canvas = Canvas(piece(0, 0)).onto(if (direction > 0) 0 else -STEP, WIDTH + STEP)
        val joiner = checkNotNull(Joiner.of(canvas, piece(direction * STEP, lower, share), direction, pixelsPerRadian = 550f))
        runBlocking {
            joiner.prepare()
            joiner.draw()
        }
        return canvas
    }

    private fun Canvas.level(x: Int, y: Int) = luma[y * width + x].toInt() and 0xFF

    @Test
    fun `without a common area there is no seam`() {
        for (left in listOf(WIDTH, WIDTH + 40, WIDTH - 20)) {
            val canvas = Canvas(piece(0, 0)).onto(0, WIDTH * 2)
            assertNull("Piece at $left", Joiner.of(canvas, piece(left, 0), 1, pixelsPerRadian = 550f))
        }
    }

    @Test
    fun `what is still apart meets at the seam`() {
        for (direction in listOf(1, -1)) {
            val canvas = joined(direction, LOWER)
            // Leaves out the border, which the piece does not fill.
            val line = (4 until canvas.width - 4).map { x ->
                val rows = LINE - 12..LINE + 12
                val weights = rows.map { maxOf(0, canvas.level(x, it) - 170) }
                rows.zip(weights) { row, weight -> row.toDouble() * weight }.sum() / weights.sum()
            }
            val fromOld = if (direction > 0) line else line.reversed()
            assertEquals(LINE.toDouble(), fromOld.first(), 0.1)
            assertEquals(LINE + LOWER.toDouble(), fromOld.last(), 0.1)
            val jump = line.zip(line.drop(8)) { a, b -> abs(a - b) }.max()
            assertTrue("Direction $direction: a jump of $jump", jump <= 1)
        }
    }

    @Test
    fun `a darker piece is evened out over the overlap`() {
        for (direction in listOf(1, -1)) {
            val canvas = joined(direction, lower = 0, share = 0.85)
            // Leaves out the border, which the piece does not fill.
            val rows = 4 until HEIGHT - 4
            val means = (4 until canvas.width - 4).map { x ->
                // Compared with the drawing, so that its own unevenness does not count.
                rows.sumOf { canvas.level(x, it) } / rows.sumOf { level(canvas.left + x, it, 0) }.toDouble()
            }
            val fromOld = if (direction > 0) means else means.reversed()
            assertEquals(1.0, fromOld.first(), 0.01)
            assertEquals(0.85, fromOld.last(), 0.01)
            val step = means.zip(means.drop(8)) { a, b -> abs(a - b) }.max()
            assertTrue("Direction $direction: a step of $step", step < 0.02)
        }
    }

    private companion object {
        const val WIDTH = 400
        const val HEIGHT = 300
        const val STEP = 140
        const val LINE = 140
        const val LOWER = 5
    }
}
