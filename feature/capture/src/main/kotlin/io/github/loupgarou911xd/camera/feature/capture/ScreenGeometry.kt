// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.feature.capture

import io.github.loupgarou911xd.camera.core.camera.FocusPoint
import kotlin.math.atan2
import kotlin.math.hypot

/**
 * Converts a point on the screen, as currently turned, to the phone's natural position, which is
 * what the camera engine expects. [displayDegrees] is the display's rotation.
 */
internal fun toNaturalPosition(point: FocusPoint, displayDegrees: Int): FocusPoint = when (displayDegrees) {
    90 -> FocusPoint(1 - point.y, point.x)
    180 -> FocusPoint(1 - point.x, 1 - point.y)
    270 -> FocusPoint(point.y, 1 - point.x)
    else -> point
}

/** Rounds a sensor angle to a quarter turn, keeping [previous] while the phone is between two. */
internal fun quarterTurn(degrees: Int, previous: Int): Int {
    val distance = Math.floorMod(degrees - previous + 180, 360) - 180
    if (distance in -60..60) return previous
    return (degrees + 45) / 90 * 90 % 360
}

/**
 * How far to turn a line on screen clockwise so that it matches the horizon, from -180 to 180.
 * [x] and [y] are gravity along the phone's edges. Null when the phone lies too flat to tell.
 */
internal fun horizonTilt(x: Float, y: Float, displayDegrees: Int): Float? {
    if (hypot(x, y) < MIN_GRAVITY) return null
    val angle = Math.toDegrees(atan2(x, y).toDouble()).toFloat() - displayDegrees
    return Math.floorMod((angle * 100).toInt() + 18_000, 36_000) / 100f - 180
}

/** The display's rotation as it would be if it followed the phone, which is held at [phoneDegrees] clockwise. */
internal fun heldDisplayDegrees(displayDegrees: Int, phoneDegrees: Int?): Int =
    if (phoneDegrees == null) displayDegrees else (360 - phoneDegrees) % 360

private const val MIN_GRAVITY = 2.5f
