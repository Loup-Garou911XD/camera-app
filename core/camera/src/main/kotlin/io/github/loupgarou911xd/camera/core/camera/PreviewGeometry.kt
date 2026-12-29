// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.core.camera

import kotlin.math.roundToInt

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

/** A rectangle on the sensor, in pixels. */
data class Area(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val width get() = right - left
    val height get() = bottom - top
}

/**
 * The square to focus and expose on. [point] is relative to the picture, which shows only the middle
 * of [region] when its [aspect] (width divided by height, unrotated) differs.
 */
fun meteringArea(point: FocusPoint, region: Area, aspect: Float): Area {
    val width = minOf(region.width, (region.height * aspect).roundToInt())
    val height = minOf(region.height, (region.width / aspect).roundToInt())
    val left = region.left + (region.width - width) / 2
    val top = region.top + (region.height - height) / 2
    val centreX = left + (point.x * width).roundToInt()
    val centreY = top + (point.y * height).roundToInt()
    val half = region.width / 16
    return Area(
        left = (centreX - half).coerceIn(left, left + width),
        top = (centreY - half).coerceIn(top, top + height),
        right = (centreX + half).coerceIn(left, left + width),
        bottom = (centreY + half).coerceIn(top, top + height),
    )
}
