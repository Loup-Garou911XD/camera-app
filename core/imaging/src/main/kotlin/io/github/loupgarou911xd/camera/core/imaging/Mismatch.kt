// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.core.imaging

import kotlin.math.roundToInt

/**
 * How badly two pictures of the same size fit, from 0 to about 1, which is what two pictures of different things give.
 * Each square is compared without its mean, so that other light does not matter, and squares with a little and with a
 * lot of contrast count alike. So bright lines that happen to meet do not hide that all else differs. Where there is
 * nothing but noise, nothing counts.
 */
internal object Mismatch {
    private const val TILE = 16

    /** Contrast up to this many times the estimated noise may still be noise. */
    private const val HIDDEN = 4f

    /** A square with this many times more contrast than that counts by half. */
    private const val CONTRAST = 6f

    /** The mismatch is small if less than about this share of the squares shows anything. */
    private const val FEW = 0.03f

    suspend fun of(a: Luma, b: Luma, noise: NoiseModel): Float = columns(a, b, noise).all

    /** What each column of squares adds, where each has as many [rows]. */
    class Columns(private val weights: FloatArray, private val sums: FloatArray, private val rows: Int) {
        val all get() = without(IntRange.EMPTY)

        /** The mismatch without [some] of the columns. */
        fun without(some: IntRange): Float {
            var weight = 0f
            var sum = 0f
            var count = 0
            for (i in weights.indices) if (i !in some) {
                weight += weights[i]
                sum += sums[i]
                count++
            }
            return if (count == 0 || rows == 0) 0f else sum / (weight + FEW * count * rows)
        }
    }

    suspend fun columns(a: Luma, b: Luma, noise: NoiseModel): Columns {
        val columns = a.width / TILE
        val rows = a.height / TILE
        val weights = FloatArray(columns * rows)
        val sums = FloatArray(columns * rows)
        inRows(rows) { part ->
            for (row in part) for (column in 0 until columns) {
                var sumA = 0
                var sumB = 0
                var squares = 0
                var products = 0
                for (y in row * TILE until (row + 1) * TILE) {
                    val from = y * a.width + column * TILE
                    for (i in from until from + TILE) {
                        val valueA = a.data[i].toInt() and 0xFF
                        val valueB = b.data[i].toInt() and 0xFF
                        sumA += valueA
                        sumB += valueB
                        squares += valueA * valueA + valueB * valueB
                        products += valueA * valueB
                    }
                }
                val n = (TILE * TILE).toFloat()
                val meanA = sumA / n
                val meanB = sumB / n
                val usual = noise.at(meanA.roundToInt()).let { it * it }
                val contrast = squares / n - meanA * meanA - meanB * meanB - 2 * usual
                // Drawing on the cylinder hides some of the noise from the estimate.
                val faint = HIDDEN * usual + 1
                if (contrast <= faint) continue
                val apart = squares / n - meanA * meanA - meanB * meanB - 2 * (products / n - meanA * meanB) - 2 * usual
                val weight = contrast / (contrast + CONTRAST * faint)
                weights[row * columns + column] = weight
                sums[row * columns + column] = weight * (apart / contrast).coerceIn(0f, 2f)
            }
        }
        fun add(tiles: FloatArray) =
            FloatArray(columns) { column -> (0 until rows).sumOf { tiles[it * columns + column].toDouble() }.toFloat() }
        return Columns(add(weights), add(sums), rows)
    }
}
