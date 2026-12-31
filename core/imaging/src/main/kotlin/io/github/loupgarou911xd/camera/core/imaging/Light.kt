// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.core.imaging

import kotlin.math.exp
import kotlin.math.ln

/** What the light of the new picture is compared with the old one, at half size: it changes evenly from place to place. */
internal class Light(private val start: Float, private val right: Float, private val down: Float) {
    fun at(x: Int, y: Int) = start + right * x + down * y

    companion object {
        private const val BLOCK = 16
        private const val ROUNDS = 6

        /**
         * Darker corners make about this: the brightness of both falls with the square of the distance from their
         * middles, so that the ratio changes evenly. Blocks that say something else are left out.
         */
        fun between(old: ByteArray, new: ByteArray, width: Int, height: Int): Light {
            val across = width / BLOCK
            val down = height / BLOCK
            val ratio = FloatArray(across * down) { i ->
                var a = 1
                var b = 1
                for (y in i / across * BLOCK until (i / across + 1) * BLOCK) {
                    for (x in y * width + i % across * BLOCK until y * width + (i % across + 1) * BLOCK) {
                        a += old[x].toInt() and 0xFF
                        b += new[x].toInt() and 0xFF
                    }
                }
                ln(b.toFloat() / a)
            }
            if (ratio.isEmpty()) return Light(1f, 0f, 0f)
            val middle = ratio.sorted()[ratio.size / 2]
            val fit = floatArrayOf(middle, 0f, 0f)
            repeat(ROUNDS) { fit(ratio, across, down, fit) }
            // Around the middle of the overlap this is as good as the exact curve.
            val whole = exp(fit[0])
            return Light(
                whole * (1 - fit[1] * width / 2 - fit[2] * height / 2),
                whole * fit[1],
                whole * fit[2],
            )
        }

        /** One round: [fit] is the middle and the two slopes, in half pixels from the middle. */
        private fun fit(ratio: FloatArray, across: Int, down: Int, fit: FloatArray) {
            var n = 0f
            var x = 0f
            var y = 0f
            var r = 0f
            var xx = 0f
            var yy = 0f
            var xy = 0f
            var xr = 0f
            var yr = 0f
            for (i in ratio.indices) {
                val atX = (i % across + 0.5f - across / 2f) * BLOCK
                val atY = (i / across + 0.5f - down / 2f) * BLOCK
                val off = (ratio[i] - fit[0] - fit[1] * atX - fit[2] * atY) / USUAL_RATIO
                val w = 1 / ((1 + off * off) * (1 + off * off))
                n += w
                x += w * atX
                y += w * atY
                r += w * ratio[i]
                xx += w * atX * atX
                yy += w * atY * atY
                xy += w * atX * atY
                xr += w * atX * ratio[i]
                yr += w * atY * ratio[i]
            }
            val sxx = xx - x * x / n + BLOCK * BLOCK
            val syy = yy - y * y / n + BLOCK * BLOCK
            val sxy = xy - x * y / n
            val sxr = xr - x * r / n
            val syr = yr - y * r / n
            val determinant = sxx * syy - sxy * sxy
            fit[1] = (sxr * syy - syr * sxy) / determinant
            fit[2] = (syr * sxx - sxr * sxy) / determinant
            fit[0] = (r - fit[1] * x - fit[2] * y) / n
        }

        private const val USUAL_RATIO = 0.05f
    }
}
