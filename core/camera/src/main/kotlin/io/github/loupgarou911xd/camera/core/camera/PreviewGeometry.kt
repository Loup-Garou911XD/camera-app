// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.core.camera

/** Degrees to turn a captured image clockwise so that it is upright. */
fun outputRotation(sensorOrientation: Int, deviceRotation: Int, facing: Facing): Int {
    val towardsUser = if (facing == Facing.FRONT) -1 else 1
    return (sensorOrientation + towardsUser * deviceRotation + 360) % 360
}

/** Maps a point in the upright preview to the same point on the unrotated sensor. */
fun focusToSensor(point: FocusPoint, sensorOrientation: Int, mirrored: Boolean): FocusPoint {
    val x = if (mirrored) 1 - point.x else point.x
    val y = point.y
    return when (sensorOrientation) {
        90 -> FocusPoint(y, 1 - x)
        180 -> FocusPoint(1 - x, 1 - y)
        270 -> FocusPoint(1 - y, x)
        else -> FocusPoint(x, y)
    }
}
