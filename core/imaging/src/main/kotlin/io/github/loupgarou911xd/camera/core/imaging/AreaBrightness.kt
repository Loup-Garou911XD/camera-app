// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.core.imaging

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.pow

/**
 * Brightens the dark areas of a picture that was taken with less light than usual, by at most the light that
 * was missing. Bright areas keep the exposure of the shots, and with it their detail.
 */
class AreaBrightness private constructor(
    private val merged: MergedPicture,
    curve: ToneCurve,
    stops: Int,
    private val map: LightMap,
) : Finish {
    private val gain = (1 shl stops).toFloat()
    private val toLight = FloatArray(FINE) { curve.toLinear(it / 16f) }
    private val below = LightMap.stopsBelowWhite(curve)

    /** The factor for an area, by how many stops it lies below white. */
    private val factor = FloatArray(STEPS + 1) { i ->
        val light = 2f.pow(-i.toFloat() / PER_STOP)
        lifted(light, gain) / light
    }

    override fun row(y: Int, argb: IntArray) {
        val width = merged.width
        val half = width / 2
        val start = y * width
        val colour = minOf(y / 2, merged.height / 2 - 1) * half
        val area = FloatArray(width)
        map.row(y, area)
        for (x in 0 until width) {
            val c = colour + minOf(x / 2, half - 1)
            val luma = calm((merged.y[start + x].toInt() and 0xFFFF).toFloat(), area[x])
            val u = (merged.u[c].toInt() and 0xFFFF) - MIDDLE
            val v = (merged.v[c].toInt() and 0xFFFF) - MIDDLE
            val r = light(luma + v * 1.402f)
            val g = light(luma - u * 0.344f - v * 0.714f)
            val b = light(luma + u * 1.772f)
            val at = (-area[x] * PER_STOP).coerceIn(0f, STEPS - 1f)
            val step = at.toInt()
            val wanted = factor[step] + (factor[step + 1] - factor[step]) * (at - step)
            // A small lamp in a dark area must not lose its colour.
            val by = minOf(wanted, 1 / maxOf(r, g, b, SMALLEST))
            argb[x] = (0xFF shl 24) or (shown(r * by) shl 16) or (shown(g * by) shl 8) or shown(b * by)
        }
    }

    /**
     * Cameras round to whole levels, which would show as steps once a dark wall is brightened. So a pixel that
     * differs from its smooth surroundings by no more than rounding explains takes their brightness.
     */
    private fun calm(luma: Float, area: Float): Float {
        val around = levelOf(area)
        val apart = abs(luma - around) / 256
        val own = ((apart - ROUNDED) / (CLEAR - ROUNDED)).coerceIn(0f, 1f)
        return around + (luma - around) * own
    }

    /** The brightness, in 1/256 levels, that lies [stops] below white. */
    private fun levelOf(stops: Float): Float {
        val at = (-stops * PER_STOP).coerceIn(0f, STEPS - 1f)
        val step = at.toInt()
        return level[step] + (level[step + 1] - level[step]) * (at - step)
    }

    private val level = FloatArray(STEPS + 1) { i ->
        // The table falls, so the first entry that is dark enough is the one.
        val wanted = -i.toFloat() / PER_STOP
        var low = 0
        var high = FINE - 1
        while (low < high) {
            val middle = (low + high) / 2
            if (below[middle] < wanted) low = middle + 1 else high = middle
        }
        val under = maxOf(low - 1, 0)
        val share = if (below[low] > below[under]) ((wanted - below[under]) / (below[low] - below[under])).coerceIn(0f, 1f) else 1f
        (under + (low - under) * share) * 16
    }

    private fun light(level: Float): Float {
        val at = (level / 16).coerceIn(0f, FINE - 1.001f)
        val step = at.toInt()
        return toLight[step] + (toLight[step + 1] - toLight[step]) * (at - step)
    }

    private fun shown(light: Float) = SHOWN[(light * LIGHT).toInt().coerceIn(0, LIGHT)].toInt() and 0xFF

    companion object {
        private const val FINE = 4_096
        private const val LIGHT = 65_535
        private const val MIDDLE = 128 * 256
        private const val PER_STOP = 64
        private const val STEPS = 13 * PER_STOP
        private const val SMALLEST = 1e-6f

        /** In levels. Up to the first a difference is rounding, from the second on it is part of the picture. */
        private const val ROUNDED = 0.6f
        private const val CLEAR = 1.2f

        /** How bright dark areas may become, so that room is left for the bright ones. */
        private const val CEILING = 0.35f

        /** Screens expect about this curve. */
        private val SHOWN = ByteArray(LIGHT + 1) { Math.round((it / LIGHT.toFloat()).pow(1 / 2.2f) * 255).toByte() }

        suspend fun of(merged: MergedPicture, curve: ToneCurve, stops: Int) =
            AreaBrightness(merged, curve, stops, LightMap.of(merged, curve))

        /** Rises everywhere, starts [gain] times as steep as [light] and ends at white. */
        private fun lifted(light: Float, gain: Float): Float {
            // With little missing, there is little to save, and an ordinary look matters more.
            if (gain <= 2f) return Brightness.brightened(light, gain)
            return light + CEILING * (1 - exp(-(gain - 1) * light / CEILING)) * (1 - light)
        }
    }
}
