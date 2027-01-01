// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.core.camera

import android.hardware.camera2.CaptureResult

/** Lamps that pulse with the mains, twice in each of its periods. */
enum class Lamps(val pulseNs: Long) {
    HZ_50(10_000_000),
    HZ_60(8_333_333),
    ;

    /** Sensors expose whole lines, so a camera that suits lamps often reports so much more or less than whole pulses. */
    val toleranceNs get() = pulseNs / 100
}

/**
 * The longest shutter time up to [shutterNs] that lets in whole pulses, so that every line of the picture gets the
 * same light. Up to a hundredth of a pulse may be missing, and the time then gets that much longer, but never longer
 * than [mostNs], the most that the lens can do. Less than one pulse cannot be helped and stays as it is, as does
 * everything without lamps.
 */
fun Lamps?.longestWithin(shutterNs: Long, mostNs: Long = Long.MAX_VALUE): Long {
    if (this == null) return shutterNs
    val pulses = minOf((shutterNs + toleranceNs) / pulseNs, mostNs / pulseNs)
    return if (pulses == 0L) shutterNs else pulses * pulseNs
}

/** From what the camera reports as [CaptureResult.STATISTICS_SCENE_FLICKER]. */
internal fun lampsOf(flicker: Int?): Lamps? = when (flicker) {
    CaptureResult.STATISTICS_SCENE_FLICKER_50HZ -> Lamps.HZ_50
    CaptureResult.STATISTICS_SCENE_FLICKER_60HZ -> Lamps.HZ_60
    else -> null
}
