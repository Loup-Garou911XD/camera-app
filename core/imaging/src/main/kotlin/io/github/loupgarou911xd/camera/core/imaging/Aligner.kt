// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.core.imaging

import kotlin.math.abs
import kotlin.math.sqrt

/**
 * How far each part of a picture has moved. There is one point every [tile] pixels, starting in the corner.
 * What is at (x, y) in the base is at (x + dx, y + dy) in the other picture.
 */
class TileShifts(
    val tile: Int,
    val columns: Int,
    val rows: Int,
    val dx: FloatArray,
    val dy: FloatArray,
    /** How much the areas still differ on average, in brightness from 0 to 255. */
    val difference: FloatArray = FloatArray(columns * rows),
)

/**
 * Compares small areas, first in a very small copy of the pictures and then in ever larger ones. Each area
 * also tells how sure it is, and in which direction: along a straight edge or in a plain sky nothing can be
 * seen moving. Unsure areas follow the movement of the whole picture and the areas around them.
 */
object Aligner {
    /** Points lie this far apart on every level, and the area compared around each is twice as wide. */
    private const val SPACING = 16
    private const val AREA = 2 * SPACING

    /** Full size would cost four times as much and gain little. */
    private const val FINEST = 1
    private const val FIRST_SEARCH = 6

    /** How strongly neighbours hold together, compared with the noise. */
    private const val STIFFNESS = 4f
    private const val ROUNDS = 12

    private const val FITS = 6

    /** How strongly every point is drawn to the common movement, compared with one neighbour. */
    private const val PULL = 0.5f

    /** The curve that noise alone can give to an area without structure, as a share of its difference. */
    private const val NOISE_CURVE = 0.12f

    suspend fun align(base: Pyramid, other: Pyramid): TileShifts {
        val finest = minOf(FINEST, base.levels.lastIndex)
        var found: Field? = null
        for (level in base.levels.lastIndex downTo finest) {
            val from = base.levels[level]
            found = settle(match(from, other.levels[level], found))
        }
        val field = found!!
        measure(base.levels[finest], other.levels[finest], field)
        val scale = (1 shl finest).toFloat()
        return TileShifts(
            SPACING shl finest,
            field.columns,
            field.rows,
            FloatArray(field.dx.size) { field.dx[it] * scale },
            FloatArray(field.dy.size) { field.dy[it] * scale },
            field.difference,
        )
    }

    /** The best shift of each point, and how fast the match gets worse around it: a bowl with these curves. */
    private class Field(val columns: Int, val rows: Int) {
        val dx = FloatArray(columns * rows)
        val dy = FloatArray(columns * rows)
        val curveX = FloatArray(columns * rows)
        val curveY = FloatArray(columns * rows)
        val curveXY = FloatArray(columns * rows)
        val hold = FloatArray(columns * rows)
        val difference = FloatArray(columns * rows)
    }

    private suspend fun match(base: Luma, other: Luma, coarser: Field?): Field {
        val columns = (base.width + SPACING - 1) / SPACING + 1
        val rows = (base.height + SPACING - 1) / SPACING + 1
        val field = Field(columns, rows)
        inRows(rows) { part ->
            for (row in part) for (column in 0 until columns) matchPoint(base, other, coarser, field, column, row)
        }
        return field
    }

    private fun matchPoint(base: Luma, other: Luma, coarser: Field?, field: Field, column: Int, row: Int) {
        val left = column * SPACING - SPACING
        val top = row * SPACING - SPACING
        var bestX = 0
        var bestY = 0
        var best = Int.MAX_VALUE
        fun attempt(dx: Int, dy: Int) {
            val difference = difference(base, other, left, top, dx, dy, best)
            if (difference < best) {
                best = difference
                bestX = dx
                bestY = dy
            }
        }
        if (coarser == null) {
            for (dy in -FIRST_SEARCH..FIRST_SEARCH) for (dx in -FIRST_SEARCH..FIRST_SEARCH) attempt(dx, dy)
        } else {
            // The point itself and its neighbours, because an edge may lie in between.
            val c = minOf(column / 2, coarser.columns - 1)
            val r = minOf(row / 2, coarser.rows - 1)
            val right = minOf(c + 1, coarser.columns - 1)
            val below = minOf(r + 1, coarser.rows - 1)
            for (near in intArrayOf(r * coarser.columns + c, r * coarser.columns + right, below * coarser.columns + c)) {
                attempt(Math.round(coarser.dx[near] * 2), Math.round(coarser.dy[near] * 2))
            }
            val fromX = bestX
            val fromY = bestY
            for (dy in -1..1) for (dx in -1..1) if (dx != 0 || dy != 0) attempt(fromX + dx, fromY + dy)
        }
        fitBowl(base, other, left, top, bestX, bestY, field, row * field.columns + column)
    }

    /** Fits a bowl through the squared differences of the best match and the eight around it. */
    private fun fitBowl(base: Luma, other: Luma, left: Int, top: Int, dx: Int, dy: Int, field: Field, at: Int) {
        val s = FloatArray(9)
        var known = true
        for (i in 0 until 9) {
            s[i] = squares(base, other, left, top, dx + i % 3 - 1, dy + i / 3 - 1)
            if (s[i] < 0) known = false
        }
        field.dx[at] = dx.toFloat()
        field.dy[at] = dy.toFloat()
        if (!known) {
            field.hold[at] = 1f
            return
        }
        val middle = s[4]
        var xx = (s[0] + s[2] + s[3] + s[5] + s[6] + s[8] - 2 * (s[1] + s[4] + s[7])) / 3
        var yy = (s[0] + s[1] + s[2] + s[6] + s[7] + s[8] - 2 * (s[3] + s[4] + s[5])) / 3
        var xy = (s[0] + s[8] - s[2] - s[6]) / 4
        val slopeX = (s[2] + s[5] + s[8] - s[0] - s[3] - s[6]) / 6
        val slopeY = (s[6] + s[7] + s[8] - s[0] - s[1] - s[2]) / 6
        // Noise can bend it the wrong way. Then nothing is known in that direction.
        xx = xx.coerceAtLeast(0f)
        yy = yy.coerceAtLeast(0f)
        val most = sqrt(xx * yy) * 0.95f
        xy = xy.coerceIn(-most, most)
        val determinant = xx * yy - xy * xy
        if (determinant > 1f) {
            field.dx[at] += ((xy * slopeY - yy * slopeX) / determinant).coerceIn(-1f, 1f)
            field.dy[at] += ((xy * slopeX - xx * slopeY) / determinant).coerceIn(-1f, 1f)
        }
        // Noise also bends it a little without any structure. Only what goes beyond that makes a point sure.
        val sureX = (xx - NOISE_CURVE * middle).coerceAtLeast(0f)
        val sureY = (yy - NOISE_CURVE * middle).coerceAtLeast(0f)
        field.curveX[at] = sureX
        field.curveY[at] = sureY
        field.curveXY[at] = if (xx > 0 && yy > 0) xy * sqrt(sureX / xx * (sureY / yy)) else 0f
        field.hold[at] = STIFFNESS * middle + 1f
    }

    /** One movement of the whole picture: a shift, a small turn and a small change of size. */
    private class Movement(val x: Float, val y: Float, val dx: Float, val dy: Float, val turn: Float, val grow: Float) {
        fun dxAt(column: Int, row: Int) = dx + grow * (column - x) - turn * (row - y)
        fun dyAt(column: Int, row: Int) = dy + grow * (row - y) + turn * (column - x)
    }

    /** Hand shake moves everything together. Points that say something else, such as a person walking, count less. */
    private fun commonMovement(field: Field): Movement {
        var movement: Movement? = null
        repeat(FITS) {
            var sum = 1e-6f
            var x = 0f
            var y = 0f
            var dx = 0f
            var dy = 0f
            val weights = FloatArray(field.dx.size) { i ->
                val sure = field.curveX[i] * field.curveY[i] - field.curveXY[i] * field.curveXY[i]
                val weight = sure / ((field.curveX[i] + field.curveY[i] + 1f) * field.hold[i])
                val off = movement?.run {
                    val offX = field.dx[i] - dxAt(i % field.columns, i / field.columns)
                    val offY = field.dy[i] - dyAt(i % field.columns, i / field.columns)
                    offX * offX + offY * offY
                } ?: 0f
                weight / (1 + off * off)
            }
            for ((i, w) in weights.withIndex()) {
                sum += w
                x += w * (i % field.columns)
                y += w * (i / field.columns)
                dx += w * field.dx[i]
                dy += w * field.dy[i]
            }
            x /= sum
            y /= sum
            dx /= sum
            dy /= sum
            var turn = 0f
            var grow = 0f
            var spread = 1e-3f
            for ((i, w) in weights.withIndex()) {
                val fromX = i % field.columns - x
                val fromY = i / field.columns - y
                turn += w * (fromX * (field.dy[i] - dy) - fromY * (field.dx[i] - dx))
                grow += w * (fromX * (field.dx[i] - dx) + fromY * (field.dy[i] - dy))
                spread += w * (fromX * fromX + fromY * fromY)
            }
            movement = Movement(x, y, dx, dy, turn / spread, grow / spread)
        }
        return movement!!
    }

    /** Starts with the common movement and lets points leave it, together with their neighbours, as far as they are sure. */
    private fun settle(measured: Field): Field {
        val columns = measured.columns
        val common = commonMovement(measured)
        val ownX = FloatArray(measured.dx.size) { measured.dx[it] - common.dxAt(it % columns, it / columns) }
        val ownY = FloatArray(measured.dy.size) { measured.dy[it] - common.dyAt(it % columns, it / columns) }
        val dx = FloatArray(ownX.size)
        val dy = FloatArray(ownY.size)
        repeat(ROUNDS) { round ->
            for (step in dx.indices) {
                // Back and forth, so that news travels both ways.
                val i = if (round % 2 == 0) step else dx.lastIndex - step
                val column = i % columns
                var sumX = 0f
                var sumY = 0f
                var count = 0
                fun neighbour(n: Int) {
                    sumX += dx[n]
                    sumY += dy[n]
                    count++
                }
                if (column > 0) neighbour(i - 1)
                if (column < columns - 1) neighbour(i + 1)
                if (i >= columns) neighbour(i - columns)
                if (i < dx.size - columns) neighbour(i + columns)
                val hold = measured.hold[i]
                val a = measured.curveX[i] + hold * (count + PULL)
                val b = measured.curveXY[i]
                val d = measured.curveY[i] + hold * (count + PULL)
                val e = measured.curveX[i] * ownX[i] + b * ownY[i] + hold * sumX
                val f = b * ownX[i] + measured.curveY[i] * ownY[i] + hold * sumY
                val determinant = a * d - b * b
                dx[i] = (e * d - b * f) / determinant
                dy[i] = (a * f - b * e) / determinant
            }
        }
        for (i in dx.indices) {
            measured.dx[i] = dx[i] + common.dxAt(i % columns, i / columns)
            measured.dy[i] = dy[i] + common.dyAt(i % columns, i / columns)
        }
        return measured
    }

    private suspend fun measure(base: Luma, other: Luma, field: Field) = inRows(field.rows) { part ->
        for (row in part) for (column in 0 until field.columns) {
            val i = row * field.columns + column
            val left = column * SPACING - SPACING
            val top = row * SPACING - SPACING
            val sum = difference(base, other, left, top, Math.round(field.dx[i]), Math.round(field.dy[i]), Int.MAX_VALUE)
            field.difference[i] = if (sum == Int.MAX_VALUE) UNKNOWN else sum.toFloat() / (AREA * AREA / 2)
        }
    }

    /** The sum for a whole area of every second row. Stops as soon as it is worse than [enough]. */
    private fun difference(base: Luma, other: Luma, left: Int, top: Int, dx: Int, dy: Int, enough: Int): Int {
        val fromX = maxOf(left, 0, -dx)
        val toX = minOf(left + AREA, base.width, base.width - dx)
        val fromY = maxOf(top, 0, -dy)
        val toY = minOf(top + AREA, base.height, base.height - dy)
        if (toX - fromX < SPACING / 2 || toY - fromY < SPACING / 2) return Int.MAX_VALUE
        val count = (toX - fromX) * ((toY - fromY + 1) / 2)
        // Areas cut off by the border are compared by their average.
        val whole = AREA * AREA / 2
        val limit = if (enough == Int.MAX_VALUE) Long.MAX_VALUE else enough.toLong() * count / whole
        var sum = 0
        val a = base.data
        val b = other.data
        for (y in fromY until toY step 2) {
            var at = y * base.width + fromX
            var there = (y + dy) * base.width + fromX + dx
            val end = at + toX - fromX
            while (at < end) {
                sum += abs((a[at].toInt() and 0xFF) - (b[there].toInt() and 0xFF))
                at++
                there++
            }
            if (sum > limit) return Int.MAX_VALUE
        }
        return (sum.toLong() * whole / count).toInt()
    }

    /** The mean squared difference times the area, or -1 if too little of it is in both pictures. */
    private fun squares(base: Luma, other: Luma, left: Int, top: Int, dx: Int, dy: Int): Float {
        val fromX = maxOf(left, 0, -dx)
        val toX = minOf(left + AREA, base.width, base.width - dx)
        val fromY = maxOf(top, 0, -dy)
        val toY = minOf(top + AREA, base.height, base.height - dy)
        if (toX - fromX < SPACING / 2 || toY - fromY < SPACING / 2) return -1f
        var sum = 0L
        val a = base.data
        val b = other.data
        for (y in fromY until toY) {
            var at = y * base.width + fromX
            var there = (y + dy) * base.width + fromX + dx
            val end = at + toX - fromX
            var row = 0
            while (at < end) {
                val d = (a[at].toInt() and 0xFF) - (b[there].toInt() and 0xFF)
                row += d * d
                at++
                there++
            }
            sum += row
        }
        return sum.toFloat() * (AREA * AREA) / ((toX - fromX) * (toY - fromY))
    }

    /** For areas that are not in both pictures. */
    private const val UNKNOWN = 255f
}
