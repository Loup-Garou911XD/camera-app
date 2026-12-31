// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.core.imaging

import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * How a camera turned light into brightness: pairs of light and brightness, each from 0 to 1 and rising, one
 * after the other.
 */
class ToneCurve(private val points: FloatArray) {
    init {
        require(points.size >= 4 && points.size % 2 == 0) { "A curve needs at least two points" }
    }

    /** The light behind a [value] from 0 to 255. */
    fun toLinear(value: Float): Float {
        val wanted = value / 255
        var i = 2
        while (i < points.size - 2 && points[i + 1] < wanted) i += 2
        val below = points[i - 1]
        val share = if (points[i + 1] > below) ((wanted - below) / (points[i + 1] - below)).coerceIn(0f, 1f) else 1f
        return points[i - 2] + (points[i] - points[i - 2]) * share
    }

    companion object {
        private const val STEPS = 64
        private const val SRGB_STEPS = 256

        /** What most cameras come close to. Unlike a plain power, it is straight near black. */
        fun srgb() = ToneCurve(
            FloatArray(SRGB_STEPS * 2) { i ->
                val brightness = i / 2 / (SRGB_STEPS - 1f)
                when {
                    i % 2 == 1 -> brightness
                    brightness <= 0.04045f -> brightness / 12.92f
                    else -> ((brightness + 0.055f) / 1.055f).pow(2.4f)
                }
            },
        )

        fun gamma(gamma: Float) = ToneCurve(
            FloatArray(STEPS * 2) { i ->
                val brightness = i / 2 / (STEPS - 1f)
                if (i % 2 == 0) brightness.pow(gamma) else brightness
            },
        )
    }
}

/** Turns a merged picture into finished pixels. */
interface Finish {
    /** Fills [argb] with row [y]. */
    fun row(y: Int, argb: IntArray)
}

/** The average brightness, from 0 to 255, that a dark picture is brought up to if it may be brightened enough. */
private const val NIGHT = 40.0

/**
 * How many times brighter [merged] should get: at least [least], and up to [most] if it would still be very dark.
 * A scene that the camera could expose well stays as it is.
 */
fun suitableGain(merged: MergedPicture, curve: ToneCurve, least: Float, most: Float): Float {
    val counts = IntArray(256)
    for (y in 0 until merged.height step 8) for (x in 0 until merged.width step 8) {
        counts[(merged.y[y * merged.width + x].toInt() and 0xFFFF) shr 8]++
    }
    val light = FloatArray(256) { curve.toLinear(it + 0.5f) }
    val total = counts.sum()

    fun average(gain: Float) =
        counts.indices.sumOf { counts[it] * 255.0 * Brightness.brightened(light[it], gain).pow(1 / 2.2f) } / total

    if (most <= least || average(least) >= NIGHT) return least
    if (average(most) <= NIGHT) return most
    var low = least
    var high = most
    repeat(16) {
        val middle = sqrt(low * high)
        if (average(middle) < NIGHT) low = middle else high = middle
    }
    return low
}

/**
 * Brightens a merged picture by [gain] as if it had been exposed longer. Lights are squeezed instead of cut
 * off, and all three colours change by the same factor, so that lamps keep their colour.
 */
class Brightness(private val merged: MergedPicture, curve: ToneCurve, gain: Float) : Finish {
    /** From brightness in 4,096 steps to light in 65,536 steps. */
    private val toLight = IntArray(FINE) { (curve.toLinear(it / 16f) * LIGHT).roundToInt() }

    /** The factor for each light, by the strongest of the three colours. */
    private val factor = FloatArray(FINE) { i ->
        val light = (i + 0.5f) / FINE
        brightened(light, gain) / light
    }

    override fun row(y: Int, argb: IntArray) {
        val half = merged.width / 2
        val start = y * merged.width
        val colour = minOf(y / 2, merged.height / 2 - 1) * half
        for (x in 0 until merged.width) {
            val c = colour + minOf(x / 2, half - 1)
            // Full range, as cameras deliver it, in 1/256 steps.
            val luma = merged.y[start + x].toInt() and 0xFFFF
            val u = (merged.u[c].toInt() and 0xFFFF) - MIDDLE
            val v = (merged.v[c].toInt() and 0xFFFF) - MIDDLE
            val r = toLight[(luma + (v * 359 shr 8) shr 4).coerceIn(0, FINE - 1)]
            val g = toLight[(luma - (u * 88 + v * 183 shr 8) shr 4).coerceIn(0, FINE - 1)]
            val b = toLight[(luma + (u * 454 shr 8) shr 4).coerceIn(0, FINE - 1)]
            val by = factor[maxOf(r, g, b) shr 4]
            argb[x] = (0xFF shl 24) or (shown(r * by) shl 16) or (shown(g * by) shl 8) or shown(b * by)
        }
    }

    private fun shown(light: Float) = SHOWN[light.toInt().coerceIn(0, LIGHT)].toInt() and 0xFF

    internal companion object {
        private const val FINE = 4_096
        private const val LIGHT = 65_535
        private const val MIDDLE = 128 * 256

        /** Up to here everything rises by the full gain, if that is not extreme. */
        private const val KNEE = 0.4f
        private const val EXTREME = 4f

        /** The more gain, the earlier the curve bends, or lamps and what they light up would turn into white patches. */
        private fun knee(gain: Float) = if (gain <= EXTREME) KNEE else KNEE * (EXTREME / gain) * (EXTREME / gain)

        /** Screens expect about this curve. */
        private val SHOWN = ByteArray(LIGHT + 1) { ((it / LIGHT.toFloat()).pow(1 / 2.2f) * 255).roundToInt().toByte() }

        fun brightened(light: Float, gain: Float): Float {
            val wanted = light * gain
            val knee = knee(gain)
            if (wanted <= knee || gain <= 1f) return wanted
            // Continues at the same slope and reaches white exactly where the camera did.
            val slope = (gain - knee) / (1 - knee)
            val share = (wanted - knee) / (gain - knee)
            return knee + (1 - knee) * slope * share / (1 + (slope - 1) * share)
        }
    }
}
