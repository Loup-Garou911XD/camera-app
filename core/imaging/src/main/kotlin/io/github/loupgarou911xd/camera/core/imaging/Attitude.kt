// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.core.imaging

import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.sin

/**
 * Where a camera looks and how it is held. The [matrix], row by row, turns a direction seen in the picture (right,
 * up, ahead) into one in the room (right, up and ahead at a yaw of 0). All angles are in degrees.
 */
class Attitude(val matrix: FloatArray) {
    init {
        require(matrix.size == 9)
    }

    /** To the right, from -180 to 180. */
    val yaw get() = degrees(atan2(matrix[2], matrix[8]))

    /** Up. */
    val pitch get() = degrees(asin(matrix[5].coerceIn(-1f, 1f)))

    /** Clockwise, as the person holding the camera sees it. */
    val roll get() = degrees(atan2(-matrix[3], matrix[4]))

    /** The same view for a picture whose upper edge is [by] degrees further clockwise. */
    fun leaned(by: Float): Attitude {
        val c = cos(radians(by))
        val s = sin(radians(by))
        val m = matrix
        return Attitude(
            FloatArray(9) { i ->
                val row = i / 3 * 3
                when (i % 3) {
                    0 -> m[row] * c - m[row + 1] * s
                    1 -> m[row] * s + m[row + 1] * c
                    else -> m[i]
                }
            },
        )
    }

    /** The same view with [by] degrees added to its yaw, for counting the yaw from another direction. */
    fun turned(by: Float): Attitude {
        val c = cos(radians(by))
        val s = sin(radians(by))
        val m = matrix
        return Attitude(
            FloatArray(9) { i ->
                when (i / 3) {
                    0 -> m[i] * c + m[i + 6] * s
                    1 -> m[i]
                    else -> m[i] * c - m[i - 6] * s
                }
            },
        )
    }

    companion object {
        fun of(yaw: Float, pitch: Float, roll: Float): Attitude {
            val cy = cos(radians(yaw))
            val sy = sin(radians(yaw))
            val cp = cos(radians(pitch))
            val sp = sin(radians(pitch))
            return Attitude(floatArrayOf(cy, -sy * sp, sy * cp, 0f, cp, sp, -sy, -cy * sp, cy * cp)).leaned(roll)
        }

        private fun radians(degrees: Float) = Math.toRadians(degrees.toDouble()).toFloat()

        private fun degrees(radians: Float) = Math.toDegrees(radians.toDouble()).toFloat()
    }
}

/** How far to turn right to get [from] one direction [to] another, from -180 to 180 degrees. */
fun turnBetween(from: Float, to: Float): Float {
    val turn = to - from
    return turn - 360 * floor((turn + 180) / 360)
}
