// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.feature.capture

import io.github.loupgarou911xd.camera.core.camera.CameraReadings
import io.github.loupgarou911xd.camera.core.camera.LensCapabilities
import io.github.loupgarou911xd.camera.core.camera.ManualControls
import io.github.loupgarou911xd.camera.core.camera.ManualExposure
import io.github.loupgarou911xd.camera.core.camera.WhiteBalance
import io.github.loupgarou911xd.camera.core.camera.limitedTo
import io.github.loupgarou911xd.camera.core.settings.AppSettings
import io.github.loupgarou911xd.camera.core.settings.SeriesKind
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/** Works out what each photo of a series is set to. */
internal object SeriesPlanner {
    /** What every photo of the chosen bracketing is set to. [fixed] says what stays the same. */
    fun photos(
        settings: AppSettings,
        fixed: ManualControls,
        lens: LensCapabilities,
        points: SeriesState,
    ): List<ManualControls> = when (settings.seriesOn(lens)) {
        SeriesKind.EXPOSURE -> fixed.exposure?.let { base ->
            exposure(base, settings.exposureShots, settings.exposureStep.stops, lens).map { fixed.copy(exposure = it) }
        }.orEmpty()

        SeriesKind.FOCUS -> {
            val range = 0f..lens.closestFocusDioptres
            val near = (points.near ?: range.endInclusive).coerceIn(range)
            val far = (points.far ?: range.start).coerceIn(range)
            focus(near, far, settings.focusShots).map { fixed.copy(focusDioptres = it) }
        }

        SeriesKind.OFF, SeriesKind.STAR_TRAILS -> emptyList()
    }

    /**
     * Keeps automatic values as they are now, so that they cannot change between photos. Null if the
     * exposure is automatic and the camera has not said what it uses.
     */
    fun fixed(manual: ManualControls, readings: CameraReadings?, lens: LensCapabilities): ManualControls? {
        val exposure = manual.exposure ?: ManualExposure(
            iso = readings?.iso ?: return null,
            shutterNs = readings.shutterNs ?: return null,
        )
        return ManualControls(
            exposure = exposure,
            focusDioptres = manual.focusDioptres ?: readings?.focusDioptres,
            whiteBalance = manual.whiteBalance.takeIf { it != WhiteBalance.Auto } ?: WhiteBalance.Locked,
        ).limitedTo(lens)
    }

    /** From dark to bright, with [base] in the middle. Photos that [lens] cannot take are left out. */
    fun exposure(base: ManualExposure, shots: Int, stepStops: Float, lens: LensCapabilities): List<ManualExposure> {
        val possible = ManualExposure(
            base.iso.coerceIn(lens.isoMin, lens.isoMax),
            base.shutterNs.coerceIn(lens.shutterMinNs, lens.shutterMaxNs),
        )
        return (-(shots / 2)..shots / 2).mapNotNull { step ->
            if (step == 0) possible else brightened(possible, 2.0.pow(step * stepStops.toDouble()), lens)
        }
    }

    /** ISO changes only where the shutter time cannot, because it adds noise. */
    private fun brightened(base: ManualExposure, factor: Double, lens: LensCapabilities): ManualExposure? {
        val wanted = base.shutterNs * factor
        val shutter = wanted.coerceIn(lens.shutterMinNs.toDouble(), lens.shutterMaxNs.toDouble())
        val iso = (base.iso * wanted / shutter).roundToInt()
        return if (iso in lens.isoMin..lens.isoMax) ManualExposure(iso, shutter.roundToLong()) else null
    }

    /** Dioptres from near to far, in even steps. Both ends are included. */
    fun focus(near: Float, far: Float, shots: Int): List<Float> {
        val closest = maxOf(near, far)
        val farthest = minOf(near, far)
        val steps = shots - 1
        return List(shots) { (closest * (steps - it) + farthest * it) / steps }.distinct()
    }
}
