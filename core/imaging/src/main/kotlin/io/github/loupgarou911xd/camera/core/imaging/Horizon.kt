// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.core.imaging

import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Which way is up in a panorama. Its photos fit each other, but as a whole it leans as the motion data of the first
 * photo did. Every other photo knows the direction of gravity as well, and together they know it better than one.
 */
internal class Horizon {
    private val sum = DoubleArray(3)

    /** Notes how a photo was [drawn], and what the motion data [said] about it. */
    fun add(drawn: Attitude, said: Attitude) {
        val m = drawn.matrix
        val up = said.matrix
        for (i in 0 until 3) sum[i] += (m[i * 3] * up[3] + m[i * 3 + 1] * up[4] + m[i * 3 + 2] * up[5]).toDouble()
    }

    /** Up, as a direction in the room that the photos were drawn in. */
    fun up(): DoubleArray {
        val length = sqrt(sum.sumOf { it * it })
        return DoubleArray(3) { sum[it] / length }
    }
}

/**
 * Where a [canvas] shows what a level panorama has at each place of the same [cylinder]. [up] is as in [Horizon]. The
 * way there changes so evenly that it is worked out at a few points only.
 */
internal class Levelling(private val canvas: Canvas, private val cylinder: Cylinder, up: DoubleArray) {
    private val columns = canvas.width / SPACING + 2
    private val rows = canvas.height / SPACING + 2
    private val right = FloatArray(columns * rows)
    private val down = FloatArray(columns * rows)

    init {
        // The shortest turn that takes a straight up to the one that was found.
        val (a, b, c) = up
        val by = 1 / (1 + b)
        for (row in 0 until rows) for (column in 0 until columns) {
            val yaw = (canvas.left + column * SPACING) / cylinder.pixelsPerRadian.toDouble()
            val height = cylinder.heightAt((row * SPACING).toDouble())
            val east = sin(yaw)
            val north = cos(yaw)
            val x = east * (1 - a * a * by) + height * a - north * a * c * by
            val y = height * b - a * east - c * north
            val z = north * (1 - c * c * by) + height * c - east * a * c * by
            var turn = atan2(x, z) - yaw
            turn -= 2 * PI * Math.round(turn / (2 * PI))
            val i = row * columns + column
            right[i] = (turn * cylinder.pixelsPerRadian).toFloat()
            down[i] = ((height - y / hypot(x, z)) * cylinder.pixelsPerRadian).toFloat()
        }
    }

    /** What a level picture could show from [canvas]: the part of each column around its middle that is known. */
    suspend fun spans(): Spans {
        val spans = Spans(canvas.width)
        inRows(canvas.width) { part ->
            for (x in part) {
                val middle = canvas.height / 2
                if (!isKnown(x, middle)) continue
                var top = middle
                while (top > 0 && isKnown(x, top - 1)) top--
                var bottom = middle + 1
                while (bottom < canvas.height && isKnown(x, bottom)) bottom++
                spans.top[x] = top
                spans.bottom[x] = bottom
            }
        }
        return spans
    }

    private fun isKnown(x: Int, y: Int): Boolean {
        val column = (x + right.at(x, y)).toInt()
        val row = y + down.at(x, y)
        if (column < 0 || column + 1 >= canvas.width) return false
        val spans = canvas.spans
        // One pixel more on each side, which the curve through four pixels needs.
        return row >= maxOf(spans.top[column], spans.top[column + 1]) + 1 &&
            row <= minOf(spans.bottom[column], spans.bottom[column + 1]) - 2
    }

    /** The colours of [count] places in a [row], from the column [from] on. */
    fun draw(row: Int, from: Int, count: Int, argb: IntArray) {
        val luma = Luma(canvas.width, canvas.height, canvas.luma)
        val halfWidth = canvas.width / 2
        val halfHeight = canvas.height / 2
        for (i in 0 until count) {
            val x = from + i + right.at(from + i, row)
            val y = row + down.at(from + i, row)
            // A colour belongs to the middle of two by two pixels.
            val u = canvas.u.between((x - 0.5f) / 2, (y - 0.5f) / 2, halfWidth, halfHeight)
            val v = canvas.v.between((x - 0.5f) / 2, (y - 0.5f) / 2, halfWidth, halfHeight)
            argb[i] = colourOf(luma.sharp(x, y).rounded(), u.rounded(), v.rounded())
        }
    }

    private fun FloatArray.at(x: Int, y: Int): Float {
        val column = x / SPACING
        val row = y / SPACING
        val fx = x % SPACING / SPACING.toFloat()
        val fy = y % SPACING / SPACING.toFloat()
        val i = row * columns + column
        val top = this[i] * (1 - fx) + this[i + 1] * fx
        val bottom = this[i + columns] * (1 - fx) + this[i + columns + 1] * fx
        return top * (1 - fy) + bottom * fy
    }

    companion object {
        private const val SPACING = 32

        /** Null if hardly a pixel would move, so that the picture stays as sharp as it is. */
        fun of(canvas: Canvas, cylinder: Cylinder, up: DoubleArray): Levelling? {
            val lean = hypot(up[0], up[2])
            return if (lean * cylinder.pixelsPerRadian < 0.5) null else Levelling(canvas, cylinder, up)
        }
    }
}
