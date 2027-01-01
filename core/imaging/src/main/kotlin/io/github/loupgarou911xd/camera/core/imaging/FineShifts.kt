// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.core.imaging

import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * The last small movement between two pictures that are aligned already, for squares of [TILE] pixels. Each square
 * speaks for itself: unlike [Aligner], nothing is taken from its neighbours, so that a small bend over the whole
 * picture stays visible. How far a square can be believed is given as one divided by the square of its usual error in
 * pixels, along each direction as in [Structure].
 */
internal class FineShifts private constructor(val columns: Int, val rows: Int) {
    private val size = columns * rows
    val dx = FloatArray(size)
    val dy = FloatArray(size)
    val xx = FloatArray(size)
    val xy = FloatArray(size)
    val yy = FloatArray(size)

    /**
     * What moves by a small step changes by its slope. Where the light differs, it changes by a number and by a share
     * of its brightness as well, so the slopes are first cleared of both.
     */
    private fun measure(base: Luma, other: Luma, noise: NoiseModel, column: Int, row: Int) {
        val a = base.data
        val b = other.data
        val width = base.width
        val half = TILE / 2
        val n = (half * half).toDouble()
        // Sums of the slopes, the brightness and the difference, and of their products.
        var x = 0.0
        var y = 0.0
        var l = 0.0
        var d = 0.0
        var sxx = 0.0
        var sxy = 0.0
        var syy = 0.0
        var sxl = 0.0
        var syl = 0.0
        var sll = 0.0
        var sxd = 0.0
        var syd = 0.0
        var sld = 0.0
        var sdd = 0.0
        for (line in 1 + row * half until 1 + (row + 1) * half) {
            for (i in line * width + 1 + column * half until line * width + 1 + (column + 1) * half) {
                fun both(at: Int) = (a[at].toInt() and 0xFF) + (b[at].toInt() and 0xFF)
                val slopeX = (both(i + 1) - both(i - 1)) / 4.0
                val slopeY = (both(i + width) - both(i - width)) / 4.0
                val light = both(i) / 2.0
                val difference = ((a[i].toInt() and 0xFF) - (b[i].toInt() and 0xFF)).toDouble()
                x += slopeX
                y += slopeY
                l += light
                d += difference
                sxx += slopeX * slopeX
                sxy += slopeX * slopeY
                syy += slopeY * slopeY
                sxl += slopeX * light
                syl += slopeY * light
                sll += light * light
                sxd += slopeX * difference
                syd += slopeY * difference
                sld += light * difference
                sdd += difference * difference
            }
        }
        val ll = sll - l * l / n + n
        val xl = sxl - x * l / n
        val yl = syl - y * l / n
        val ld = sld - l * d / n
        // Of the slopes, noise alone gives a part. Those of both pictures are averaged, which halves it.
        val usual = noise.at((l / n).roundToInt()).let { it * it / 4.0 } * n
        val gxx = sxx - x * x / n - xl * xl / ll - usual * MORE_THAN_NOISE
        val gyy = syy - y * y / n - yl * yl / ll - usual * MORE_THAN_NOISE
        val gxy = sxy - x * y / n - xl * yl / ll
        val gxd = sxd - x * d / n - xl * ld / ll
        val gyd = syd - y * d / n - yl * ld / ll
        val gdd = (sdd - d * d / n - ld * ld / ll).coerceAtLeast(0.0)
        // Without any slope nothing is known. A little is added, so that there is always an answer.
        val few = n * FAINT
        val hxx = maxOf(gxx, 0.0) + few
        val hyy = maxOf(gyy, 0.0) + few
        val most = sqrt(maxOf(gxx, 0.0) * maxOf(gyy, 0.0))
        val hxy = gxy.coerceIn(-most, most)
        val determinant = hxx * hyy - hxy * hxy
        val shiftX = (hyy * gxd - hxy * gyd) / determinant
        val shiftY = (hxx * gyd - hxy * gxd) / determinant
        val left = ((gdd - shiftX * gxd - shiftY * gyd) / n).coerceAtLeast(0.0) + LEAST_ERROR
        // Pixels at half size are twice as large. Even a perfect square is not believed beyond a certain limit.
        val i = row * columns + column
        dx[i] = (2 * shiftX).toFloat()
        dy[i] = (2 * shiftY).toFloat()
        val wxx = (hxx - few) / left / 4
        val wyy = (hyy - few) / left / 4
        val wxy = hxy / left / 4
        val by = 1 + (wxx + wyy) * BEST * BEST
        xx[i] = (wxx / by).toFloat()
        yy[i] = (wyy / by).toFloat()
        xy[i] = (wxy / by).toFloat()
    }

    companion object {
        const val TILE = 32

        /** The middle of the first square, in pixels. */
        const val FIRST = 1.5f + TILE / 2

        /** In pixels: the error that every square may have, however clear it is. */
        private const val BEST = 0.4
        private const val MORE_THAN_NOISE = 3.0
        private const val FAINT = 0.05
        private const val LEAST_ERROR = 0.2

        /** Both have the same size and at least two levels. */
        suspend fun of(base: Pyramid, other: Pyramid): FineShifts {
            val a = base.levels[1]
            val b = other.levels[1]
            val noise = NoiseModel.estimate(a)
            val shifts = FineShifts((a.width - 2) / (TILE / 2), (a.height - 2) / (TILE / 2))
            inRows(shifts.rows) { part ->
                for (row in part) for (column in 0 until shifts.columns) shifts.measure(a, b, noise, column, row)
            }
            return shifts
        }
    }
}
