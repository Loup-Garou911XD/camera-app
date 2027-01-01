// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.core.imaging

import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * How well a movement could be seen around each point of a [TileShifts], from 0 to 1, along each direction: nothing in
 * a plain sky, and along a straight edge only what is across it. For a movement (x, y), the sureness is
 * `xx * x * x + 2 * xy * x * y + yy * y * y`.
 */
internal class Structure(val xx: FloatArray, val xy: FloatArray, val yy: FloatArray) {
    /** Makes a point count for nothing. */
    fun forget(i: Int) {
        xx[i] = 0f
        xy[i] = 0f
        yy[i] = 0f
    }

    companion object {
        /** Slopes this steep, in levels for each pixel and squared, are half sure even without noise. */
        private const val FAINT = 0.3f

        /** Noise alone gives some slope. Only what goes beyond this many times as much counts. */
        private const val BEYOND_NOISE = 1.6f

        suspend fun of(base: Pyramid, shifts: TileShifts): Structure {
            val level = minOf(1, base.levels.lastIndex)
            val luma = base.levels[level]
            val spacing = shifts.tile shr level
            val noise = NoiseModel.estimate(luma)
            val size = shifts.columns * shifts.rows
            val structure = Structure(FloatArray(size), FloatArray(size), FloatArray(size))
            inRows(shifts.rows) { part ->
                for (row in part) for (column in 0 until shifts.columns) {
                    structure.measure(luma, noise, column * spacing, row * spacing, spacing, row * shifts.columns + column)
                }
            }
            return structure
        }

        private fun Structure.measure(luma: Luma, noise: NoiseModel, x: Int, y: Int, reach: Int, at: Int) {
            val data = luma.data
            var sumXX = 0L
            var sumXY = 0L
            var sumYY = 0L
            var level = 0L
            var count = 0
            for (row in maxOf(y - reach, 1) until minOf(y + reach, luma.height - 1)) {
                var i = row * luma.width + maxOf(x - reach, 1)
                val end = row * luma.width + minOf(x + reach, luma.width - 1)
                while (i < end) {
                    val dx = (data[i + 1].toInt() and 0xFF) - (data[i - 1].toInt() and 0xFF)
                    val dy = (data[i + luma.width].toInt() and 0xFF) - (data[i - luma.width].toInt() and 0xFF)
                    sumXX += dx * dx
                    sumXY += dx * dy
                    sumYY += dy * dy
                    level += data[i].toInt() and 0xFF
                    count++
                    i++
                }
            }
            if (count == 0) return
            // The difference of two pixels that are two apart is twice the slope.
            val usual = noise.at((level.toFloat() / count).roundToInt()).let { it * it / 2 }
            val slopeX = (sumXX / 4f / count - BEYOND_NOISE * usual).coerceAtLeast(0f)
            val slopeY = (sumYY / 4f / count - BEYOND_NOISE * usual).coerceAtLeast(0f)
            val most = sqrt(slopeX * slopeY)
            val whole = slopeX + slopeY + usual + FAINT
            xx[at] = slopeX / whole
            yy[at] = slopeY / whole
            xy[at] = (sumXY / 4f / count).coerceIn(-most, most) / whole
        }
    }
}
