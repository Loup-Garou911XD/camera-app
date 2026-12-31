// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.core.imaging

import kotlin.math.abs

/**
 * How far each part of a picture has moved. There is one point every [tile] pixels, starting in the corner.
 * What is at (x, y) in the base is at (x + dx, y + dy) in the other picture.
 */
class TileShifts(val tile: Int, val columns: Int, val rows: Int, val dx: FloatArray, val dy: FloatArray)

object Aligner {
    /** Points lie this far apart on every level, and the area compared around each is twice as wide. */
    private const val SPACING = 16

    /** Full size would cost four times as much and gain little. */
    private const val FINEST = 1
    private const val FIRST_SEARCH = 6

    suspend fun align(base: Pyramid, other: Pyramid): TileShifts {
        val finest = minOf(FINEST, base.levels.lastIndex)
        var found: Shifts? = null
        for (level in base.levels.lastIndex downTo finest) {
            found = search(base.levels[level], other.levels[level], found)
        }
        val scale = 1 shl finest
        return found!!.run {
            TileShifts(SPACING * scale, columns, rows, FloatArray(dx.size) { dx[it] * scale.toFloat() }, FloatArray(dy.size) { dy[it] * scale.toFloat() })
        }
    }

    private class Shifts(val columns: Int, val rows: Int, val dx: IntArray, val dy: IntArray)

    private suspend fun search(base: Luma, other: Luma, coarser: Shifts?): Shifts {
        val columns = (base.width + SPACING - 1) / SPACING + 1
        val rows = (base.height + SPACING - 1) / SPACING + 1
        val found = Shifts(columns, rows, IntArray(columns * rows), IntArray(columns * rows))
        inRows(rows) { part ->
            for (row in part) for (column in 0 until columns) searchPoint(base, other, coarser, found, column, row)
        }
        return found
    }

    private fun searchPoint(base: Luma, other: Luma, coarser: Shifts?, found: Shifts, column: Int, row: Int) {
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
            for ((nc, nr) in arrayOf(c to r, minOf(c + 1, coarser.columns - 1) to r, c to minOf(r + 1, coarser.rows - 1))) {
                attempt(coarser.dx[nr * coarser.columns + nc] * 2, coarser.dy[nr * coarser.columns + nc] * 2)
            }
            val fromX = bestX
            val fromY = bestY
            for (dy in -1..1) for (dx in -1..1) if (dx != 0 || dy != 0) attempt(fromX + dx, fromY + dy)
        }
        found.dx[row * found.columns + column] = bestX
        found.dy[row * found.columns + column] = bestY
    }

    /** Every second row is enough. Stops as soon as it is worse than [enough]. */
    private fun difference(base: Luma, other: Luma, left: Int, top: Int, dx: Int, dy: Int, enough: Int): Int {
        val fromX = maxOf(left, 0, -dx)
        val toX = minOf(left + 2 * SPACING, base.width, base.width - dx)
        val fromY = maxOf(top, 0, -dy)
        val toY = minOf(top + 2 * SPACING, base.height, base.height - dy)
        val count = (toX - fromX) * ((toY - fromY + 1) / 2)
        if (toX - fromX < SPACING / 2 || toY - fromY < SPACING / 2) return Int.MAX_VALUE
        // Areas cut off by the border are compared by their average.
        val whole = 2 * SPACING * SPACING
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
}
