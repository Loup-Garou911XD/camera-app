// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.feature.capture

import io.github.loupgarou911xd.camera.core.camera.CameraReadings
import io.github.loupgarou911xd.camera.core.camera.Lamps
import io.github.loupgarou911xd.camera.core.camera.LensCapabilities
import io.github.loupgarou911xd.camera.core.camera.ManualExposure
import io.github.loupgarou911xd.camera.core.camera.longestWithin
import kotlin.math.ceil
import kotlin.math.roundToInt

/** [shots] of the same [exposure], which is [stops] darker than the automatic one. */
internal data class HdrPlan(val exposure: ManualExposure, val shots: Int, val stops: Int)

/** Which shares of a picture are blown out and very dark, from 0 to 1. */
internal data class Contrast(val blown: Float, val dark: Float)

private const val VERY_DARK = 40

internal fun contrast(frame: LumaFrame): Contrast {
    val row = ByteArray(frame.width)
    var blown = 0
    var dark = 0
    for (y in 0 until frame.height) {
        frame.readRow(y, row)
        for (value in row) {
            val luma = value.toInt() and 0xFF
            if (luma >= NEARLY_WHITE) blown++ else if (luma <= VERY_DARK) dark++
        }
    }
    val all = (frame.width * frame.height).toFloat()
    return Contrast(blown / all, dark / all)
}

/** Decides when a scene needs HDR and how its shots are taken. */
internal object HdrPlanner {
    private const val STRONG_BLOWN = 0.02f
    private const val STRONG_DARK = 0.15f

    /** With this much blown out, as by bright windows and skies, nothing has to be dark. */
    private const val STRONG_BLOWN_ALONE = 0.05f

    /** From these shares on, one and two stops do not save enough. */
    private const val TWO_STOPS = 0.05f
    private const val THREE_STOPS = 0.1f
    private const val MOST_STOPS = 3

    /** [wasStrong] keeps the answer steady while the contrast is close to the limit. */
    fun isStrong(contrast: Contrast, wasStrong: Boolean): Boolean =
        if (wasStrong) {
            contrast.blown > STRONG_BLOWN_ALONE / 2 || contrast.blown > STRONG_BLOWN / 2 && contrast.dark > STRONG_DARK / 2
        } else {
            contrast.blown >= STRONG_BLOWN_ALONE || contrast.blown >= STRONG_BLOWN && contrast.dark >= STRONG_DARK
        }

    /**
     * [blown] is the share that is blown out, or null if unknown. Returns null if the camera does not tell its
     * exposure or cannot expose any less.
     */
    fun plan(readings: CameraReadings, blown: Float?, lens: LensCapabilities): HdrPlan? {
        val usual = (readings.iso ?: return null).toDouble() * (readings.shutterNs ?: return null)
        val wanted = when {
            blown == null || blown < TWO_STOPS -> 1
            blown <= THREE_STOPS -> 2
            else -> MOST_STOPS
        }
        val least = lens.isoMin.toDouble() * lens.shutterMinNs
        // The automatic exposure may brighten beyond the sensor's own ISO. The shots cannot, so they are darker still.
        val fewest = (1..MOST_STOPS).firstOrNull { usual / (1 shl it) / readings.shutterNs!! <= lens.isoMax } ?: return null
        val darkestFirst = maxOf(wanted, fewest) downTo fewest
        readings.lamps?.let { lamps ->
            for (stops in darkestFirst) {
                val exposure = inWholePulses(usual / (1 shl stops), readings.shutterNs!!, lamps, lens) ?: continue
                return planOf(exposure, stops)
            }
        }
        val stops = darkestFirst.firstOrNull { usual / (1 shl it) >= least } ?: return null
        val needed = usual / (1 shl stops)
        // Rounded up, so that the shutter never gets longer than it was.
        val iso = ceil(needed / readings.shutterNs!!).toInt().coerceIn(lens.isoMin, lens.isoMax)
        val shutter = (needed / iso).toLong().coerceIn(lens.shutterMinNs, lens.shutterMaxNs)
        return planOf(ManualExposure(iso, shutter), stops)
    }

    /** [needed] is ISO times shutter. Null if no ISO of the lens reaches it with whole pulses within about [longestNs]. */
    private fun inWholePulses(needed: Double, longestNs: Long, lamps: Lamps, lens: LensCapabilities): ManualExposure? {
        val shutter = lamps.longestWithin(minOf((needed / lens.isoMin).toLong(), longestNs), lens.shutterMaxNs)
        if (shutter < lamps.pulseNs) return null
        // Not rounded up: a 60th of a second is a little more than two pulses, which must not ask for ISO above the limit.
        val iso = (needed / shutter).roundToInt().coerceAtLeast(lens.isoMin)
        return if (iso <= lens.isoMax) ManualExposure(iso, shutter) else null
    }

    private fun planOf(exposure: ManualExposure, stops: Int) = HdrPlan(exposure, shots = 2 + 2 * stops, stops)
}
