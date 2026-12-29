// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.core.camera

import kotlin.math.abs
import kotlin.math.roundToInt

/** A lens button. [zoom] is what to set on [lens]; [label] is relative to the main lens. */
data class LensChoice(val lens: LensCapabilities, val zoom: Float, val label: String)

object LensCatalog {
    // Slightly over 0.1 so that float rounding does not separate equal steps.
    private const val DUPLICATE_DISTANCE = 0.101f

    fun choices(all: List<LensCapabilities>, facing: Facing): List<LensChoice> {
        val lenses = all.filter { it.facing == facing }
        val main = lenses.firstOrNull() ?: return emptyList()

        val choices = mutableListOf(1f to LensChoice(main, 1f, label(1f)))
        if (main.isLogical && main.zoomMin < 1f) {
            val widest = roundToTenth(main.zoomMin)
            choices += widest to LensChoice(main, main.zoomMin, label(widest))
        }
        for (lens in lenses.drop(1)) {
            val relative = roundToTenth(magnification(lens) / magnification(main))
            val reachedByMain = main.isLogical && relative in main.zoomMin..main.zoomMax
            val duplicate = choices.any { (other, _) -> abs(other - relative) < DUPLICATE_DISTANCE }
            if (!reachedByMain && !duplicate) choices += relative to LensChoice(lens, 1f, label(relative))
        }
        return choices.sortedBy { it.first }.map { it.second }
    }

    private fun magnification(lens: LensCapabilities) = lens.focalLengthMm / lens.sensorWidthMm

    private fun roundToTenth(value: Float) = (value * 10).roundToInt() / 10f

    private fun label(zoom: Float) = zoom.toString().removeSuffix(".0") + "x"
}
