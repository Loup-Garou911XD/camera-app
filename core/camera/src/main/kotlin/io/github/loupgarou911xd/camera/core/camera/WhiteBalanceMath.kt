// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.core.camera

/**
 * How a sensor sees colour under one or two known lights. Matrices are three rows of three:
 * [toSensor1] turns XYZ into sensor colours, and [forward1] turns balanced sensor colours into XYZ under D50.
 */
data class ColorCalibration(
    val kelvin1: Int,
    val toSensor1: List<Float>,
    val forward1: List<Float>,
    val kelvin2: Int? = null,
    val toSensor2: List<Float>? = null,
    val forward2: List<Float>? = null,
) {
    /** Some cameras fill these in without meaning. Colours made from that would be far off. */
    val isUsable get() = listOf(toSensor1, forward1).none { it == UNCHANGED || it.all { value -> value == 0f } }

    private companion object {
        val UNCHANGED = listOf(1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f)
    }
}

/** Turns a colour temperature into sensor settings, the way the DNG format describes it. */
object WhiteBalanceMath {
    /** Red, green and blue gains, of which the smallest is 1. */
    fun gains(kelvin: Int, calibration: ColorCalibration): FloatArray {
        val matrix = mix(kelvin, calibration, calibration.toSensor1, calibration.toSensor2)
        val neutral = multiply(matrix, whitePoint(kelvin)).map { it.coerceAtLeast(MIN_NEUTRAL) }
        val highest = neutral.max()
        return FloatArray(3) { highest / neutral[it] }
    }

    /** From balanced sensor colours to linear sRGB, as three rows of three. */
    fun toSrgb(kelvin: Int, calibration: ColorCalibration): FloatArray {
        val forward = mix(kelvin, calibration, calibration.forward1, calibration.forward2)
        return FloatArray(9) { at -> (0..2).map { XYZ_TO_SRGB[at / 3 * 3 + it] * forward[it * 3 + at % 3] }.sum() }
    }

    /** Light changes evenly with the inverse of its temperature. */
    private fun mix(kelvin: Int, calibration: ColorCalibration, first: List<Float>, second: List<Float>?): List<Float> {
        val other = calibration.kelvin2
        if (second == null || other == null || other == calibration.kelvin1) return first
        val from = 1f / calibration.kelvin1
        val share = ((1f / kelvin - from) / (1f / other - from)).coerceIn(0f, 1f)
        return first.zip(second) { a, b -> a + (b - a) * share }
    }

    private fun multiply(matrix: List<Float>, vector: FloatArray) =
        List(3) { row -> (0..2).map { matrix[row * 3 + it] * vector[it] }.sum() }

    /** Lamps glow like a heated body and the sky follows the daylight curve. Between them the two are blended. */
    private fun whitePoint(kelvin: Int): FloatArray {
        val t = kelvin.toDouble()
        val sky = ((t - LAMP) / (DAYLIGHT - LAMP)).coerceIn(0.0, 1.0)
        val lamp = heatedBody(t)
        val day = daylight(t.coerceAtLeast(LAMP))
        val x = lamp.first + (day.first - lamp.first) * sky
        val y = lamp.second + (day.second - lamp.second) * sky
        return floatArrayOf((x / y).toFloat(), 1f, ((1 - x - y) / y).toFloat())
    }

    private fun daylight(t: Double): Pair<Double, Double> {
        val x = if (t <= 7_000) {
            -4.6070e9 / (t * t * t) + 2.9678e6 / (t * t) + 0.09911e3 / t + 0.244063
        } else {
            -2.0064e9 / (t * t * t) + 1.9018e6 / (t * t) + 0.24748e3 / t + 0.237040
        }
        return x to -3.000 * x * x + 2.870 * x - 0.275
    }

    /** The usual cubic fit, good from 1,667 to 25,000 K. */
    private fun heatedBody(t: Double): Pair<Double, Double> {
        val x = if (t <= 4_000) {
            -0.2661239e9 / (t * t * t) - 0.2343589e6 / (t * t) + 0.8776956e3 / t + 0.179910
        } else {
            -3.0258469e9 / (t * t * t) + 2.1070379e6 / (t * t) + 0.2226347e3 / t + 0.240390
        }
        val y = when {
            t <= 2_222 -> -1.1063814 * x * x * x - 1.34811020 * x * x + 2.18555832 * x - 0.20219683
            t <= 4_000 -> -0.9549476 * x * x * x - 1.37418593 * x * x + 2.09137015 * x - 0.16748867
            else -> 3.0817580 * x * x * x - 5.87338670 * x * x + 3.75112997 * x - 0.37001483
        }
        return x to y
    }

    private const val LAMP = 4_000.0
    private const val DAYLIGHT = 5_000.0

    /** Stops an odd matrix from asking for endless or negative gains. */
    private const val MIN_NEUTRAL = 0.05f

    /** For XYZ under D50, which is what forward matrices give. */
    private val XYZ_TO_SRGB = floatArrayOf(
        3.1339f, -1.6169f, -0.4906f,
        -0.9788f, 1.9161f, 0.0335f,
        0.0719f, -0.2290f, 1.4052f,
    )
}
