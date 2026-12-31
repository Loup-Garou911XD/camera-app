// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.core.imaging

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sqrt

/** The typical noise of one pixel at each brightness from 0 to 255. */
class NoiseModel(private val levels: FloatArray) {
    fun at(luma: Int): Float = levels[luma]

    companion object {
        private const val BLOCK = 16
        private const val BINS = 16
        private const val ENOUGH = 4
        private const val LARGE = 1_024

        /**
         * Looks at small blocks with a filter that ignores slopes, and trusts the calmest ones of each
         * brightness, because the others have texture. Camera noise grows evenly with brightness.
         */
        fun estimate(luma: Luma): NoiseModel {
            val found = Array(BINS) { mutableListOf<Float>() }
            val means = FloatArray(BINS)
            // Of a large picture, a part spread over all of it says enough.
            val step = BLOCK * (luma.width / LARGE + 1)
            for (top in 0..luma.height - BLOCK step step) for (left in 0..luma.width - BLOCK step step) {
                var mean = 0
                var rough = 0
                for (y in top + 1 until top + BLOCK - 1) for (x in left + 1 until left + BLOCK - 1) {
                    val at = y * luma.width + x
                    fun value(i: Int) = luma.data[i].toInt() and 0xFF
                    val corners = value(at - luma.width - 1) + value(at - luma.width + 1) +
                        value(at + luma.width - 1) + value(at + luma.width + 1)
                    val sides = value(at - 1) + value(at + 1) + value(at - luma.width) + value(at + luma.width)
                    rough += abs(corners - 2 * sides + 4 * value(at))
                    mean += value(at)
                }
                val count = (BLOCK - 2) * (BLOCK - 2)
                val bin = mean / count * BINS / 256
                found[bin] += rough * sqrt(PI / 2).toFloat() / 6 / count
                means[bin] += mean.toFloat() / count
            }
            // A straight line through the squares, weighted by how many blocks speak for each brightness.
            var n = 0f
            var x = 0f
            var y = 0f
            var xx = 0f
            var xy = 0f
            for (bin in 0 until BINS) {
                val blocks = found[bin].size
                if (blocks < ENOUGH) continue
                val calm = found[bin].sorted()[blocks / 4]
                val weight = sqrt(blocks.toFloat())
                val mean = means[bin] / blocks
                n += weight
                x += weight * mean
                y += weight * calm * calm
                xx += weight * mean * mean
                xy += weight * mean * calm * calm
            }
            if (n == 0f) return NoiseModel(FloatArray(256) { 1f })
            val spread = n * xx - x * x
            val slope = if (spread > 1f) ((n * xy - x * y) / spread).coerceAtLeast(0f) else 0f
            val start = (y - slope * x) / n
            return NoiseModel(FloatArray(256) { sqrt((start + slope * it).coerceAtLeast(LEAST)) })
        }

        /** Rounding to whole numbers alone gives this much. */
        private const val LEAST = 1f / 12
    }
}

/** Grows with the fine detail of a picture. Only shots of the same scene and exposure can be compared. */
fun sharpness(pyramid: Pyramid): Double {
    val luma = pyramid.levels[minOf(1, pyramid.levels.lastIndex)]
    var sum = 0L
    for (y in 0 until luma.height - 1 step 2) {
        val from = y * luma.width
        var row = 0
        for (at in from until from + luma.width - 1) {
            val value = luma.data[at].toInt() and 0xFF
            val across = (luma.data[at + 1].toInt() and 0xFF) - value
            val down = (luma.data[at + luma.width].toInt() and 0xFF) - value
            row += across * across + down * down
        }
        sum += row
    }
    return sum.toDouble() / (luma.width * (luma.height / 2))
}
