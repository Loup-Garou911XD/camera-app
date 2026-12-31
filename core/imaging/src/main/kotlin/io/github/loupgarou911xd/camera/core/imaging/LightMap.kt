// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.core.imaging

import kotlin.math.abs
import kotlin.math.log2
import kotlin.math.pow

/**
 * How bright the area around each pixel is, without its fine detail. Strong edges stay exactly where they are.
 *
 * This is a guided filter: in every part of the picture, the area is a straight line `slope * pixel + start` of
 * the pixel's own brightness in stops. Where little changes, the slope is near 0 and the map shows the average.
 * Across a strong edge it is near 1 and the map follows the picture. Slopes and starts vary slowly, so they are
 * worked out on a small copy.
 */
class LightMap private constructor(
    private val merged: MergedPicture,
    private val stops: FloatArray,
    private val around: FloatArray,
    private val cell: Int,
    private val columns: Int,
    private val rows: Int,
    private val slope: FloatArray,
    private val start: FloatArray,
) {
    /** The light around ([x], [y]), from 0 to 1. */
    fun at(x: Int, y: Int): Float = FloatArray(merged.width).also { row(y, it) }[x].let { maxOf(2f.pow(it) - BLACK, 0f) }

    /** Which cells each column of the picture lies between, and how close it is to the right one. */
    private val left = IntArray(merged.width) { fromLeft(it).toInt() }
    private val share = FloatArray(merged.width) { fromLeft(it) - left[it] }

    private fun fromLeft(x: Int) = ((x + 0.5f) / cell - 0.5f).coerceIn(0f, columns - 1f)

    /** One divided by how many stops one more level of brightness is. In the dark, that is a lot. */
    private val levelsPerStop = FloatArray(stops.size) { i ->
        val low = minOf(i, stops.size - 1 - LEVEL)
        1 / (stops[low + LEVEL] - stops[low])
    }

    /** Fills [into] with the light around each pixel of row [y] in stops below white. */
    internal fun row(y: Int, into: FloatArray) {
        val fromTop = ((y + 0.5f) / cell - 0.5f).coerceIn(0f, rows - 1f)
        val around = between(around, fromTop)
        val slope = between(slope, fromTop)
        val start = between(start, fromTop)
        val first = y * merged.width
        for (x in 0 until merged.width) {
            val l = left[x]
            val f = share[x]
            val brightness = (merged.y[first + x].toInt() and 0xFFFF) shr 4
            val near = around[l] + (around[l + 1] - around[l]) * f
            // Cameras round to whole levels, so a difference from the surroundings that rounding explains does not count.
            val apart = stops[brightness] - near
            val levels = abs(apart) * levelsPerStop[brightness]
            val own = when {
                levels >= CLEAR -> stops[brightness]
                levels <= ROUNDED -> near
                else -> near + apart * (levels - ROUNDED) * PER_CLEAR
            }
            into[x] = minOf((slope[l] + (slope[l + 1] - slope[l]) * f) * own + start[l] + (start[l + 1] - start[l]) * f, 0f)
        }
    }

    /** One row of cells between two others, with its last value twice. */
    private fun between(values: FloatArray, fromTop: Float): FloatArray {
        val top = fromTop.toInt()
        val above = top * columns
        val below = minOf(top + 1, rows - 1) * columns
        val share = fromTop - top
        return FloatArray(columns + 1) { i ->
            val column = minOf(i, columns - 1)
            values[above + column] * (1 - share) + values[below + column] * share
        }
    }

    companion object {
        /** One of 256 levels, in 4,096 steps. */
        private const val LEVEL = 16

        /** In levels. Up to the first a difference is rounding, from the second on it is part of the picture. */
        internal const val ROUNDED = 0.6f
        internal const val CLEAR = 1.2f
        internal const val PER_CLEAR = 1 / (CLEAR - ROUNDED)

        /** The small copy is about this wide. */
        private const val SMALL = 512
        private const val LEAST_CELL = 4

        /** How far an area reaches, as a share of the small copy's width. */
        private const val REACH = 20

        /** In stops squared. Changes much smaller than this are detail, much larger ones are edges. */
        private const val EDGE = 0.4f

        /** Light below this is black. */
        private const val BLACK = 1f / 4_096

        /** From brightness in 4,096 steps to stops below white. */
        internal fun stopsBelowWhite(curve: ToneCurve) = FloatArray(4_096) { log2(curve.toLinear(it / 16f) + BLACK) }

        suspend fun of(merged: MergedPicture, curve: ToneCurve): LightMap {
            val stops = stopsBelowWhite(curve)
            val cell = maxOf(LEAST_CELL, merged.width / SMALL)
            val columns = (merged.width + cell - 1) / cell
            val rows = (merged.height + cell - 1) / cell
            val small = FloatArray(columns * rows)
            inRows(rows) { part ->
                for (row in part) for (column in 0 until columns) {
                    var sum = 0f
                    var count = 0
                    for (y in row * cell until minOf((row + 1) * cell, merged.height)) {
                        for (x in column * cell until minOf((column + 1) * cell, merged.width)) {
                            sum += stops[(merged.y[y * merged.width + x].toInt() and 0xFFFF) shr 4]
                            count++
                        }
                    }
                    small[row * columns + column] = sum / count
                }
            }
            val reach = maxOf(1, columns / REACH)
            val mean = averaged(small, columns, rows, reach)
            val squares = averaged(FloatArray(small.size) { small[it] * small[it] }, columns, rows, reach)
            val slope = FloatArray(small.size) { i ->
                val spread = (squares[i] - mean[i] * mean[i]).coerceAtLeast(0f)
                spread / (spread + EDGE)
            }
            val start = FloatArray(small.size) { mean[it] * (1 - slope[it]) }
            return LightMap(
                merged, stops, averaged(small, columns, rows, reach = 1), cell, columns, rows, averaged(slope, columns, rows, reach), averaged(start, columns, rows, reach),
            )
        }

        /** The average over all cells within [reach] to each side, or fewer at the border. */
        private suspend fun averaged(values: FloatArray, columns: Int, rows: Int, reach: Int): FloatArray {
            val across = FloatArray(values.size)
            inRows(rows) { part ->
                for (row in part) slide(columns, reach, { values[row * columns + it] }) { i, average -> across[row * columns + i] = average }
            }
            val both = FloatArray(values.size)
            inRows(columns) { part ->
                for (column in part) slide(rows, reach, { across[it * columns + column] }) { i, average -> both[i * columns + column] = average }
            }
            return both
        }

        private inline fun slide(size: Int, reach: Int, value: (Int) -> Float, result: (Int, Float) -> Unit) {
            var sum = 0.0
            var count = 0
            for (i in 0 until minOf(reach, size)) {
                sum += value(i)
                count++
            }
            for (i in 0 until size) {
                if (i + reach < size) {
                    sum += value(i + reach)
                    count++
                }
                if (i - reach - 1 >= 0) {
                    sum -= value(i - reach - 1)
                    count--
                }
                result(i, (sum / count).toFloat())
            }
        }
    }
}
