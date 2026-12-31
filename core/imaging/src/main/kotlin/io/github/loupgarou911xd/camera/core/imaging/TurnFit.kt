// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.core.imaging

import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/** A lens of this focal length, looking in this direction. */
internal class View(val attitude: Attitude, val focalPixels: Float)

/** A [View], and how sure its focal length is: one divided by the square of its usual error, which is a share. */
internal class Fitted(val view: View, val focalSureness: Double)

/**
 * Finds the view of a photo from places that it shares with the photo before. Both have the same lens. If its focal
 * length is wrong, places at the side of a photo are off in another way than those in the middle, which no movement
 * explains. So the places tell the focal length and the attitude at the same time.
 *
 * Places are a yaw in radians and a height above the horizon at a distance of 1.
 */
internal class TurnFit(private val count: Int) {
    /** Where something is in the photo before, and where it is in the new one as drawn so far. */
    val fromYaw = DoubleArray(count)
    val fromHeight = DoubleArray(count)
    val toYaw = DoubleArray(count)
    val toHeight = DoubleArray(count)

    /** How sure each place is along each direction: one divided by the square of its usual error in pixels. */
    val xx = DoubleArray(count)
    val xy = DoubleArray(count)
    val yy = DoubleArray(count)

    /**
     * [before] is how the photo before was drawn, and [drawn] how the new one was. [guess] is what the motion data say,
     * and [focalSureness] tells how sure its focal length is. [pixel] is the size of a pixel in the units of the places.
     * Places further off than [loose] pixels count little: many at first, and then ever fewer.
     */
    fun fit(before: View, drawn: View, guess: View, focalSureness: Double, pixel: Double, loose: Double): Fitted {
        val angles = doubleArrayOf(
            drawn.attitude.yaw.toDouble(), drawn.attitude.pitch.toDouble(), drawn.attitude.roll.toDouble(), 0.0,
        )
        val wanted = doubleArrayOf(
            angles[0] + turnBetween(drawn.attitude.yaw, guess.attitude.yaw),
            guess.attitude.pitch.toDouble(),
            angles[2] + turnBetween(drawn.attitude.roll, guess.attitude.roll),
            (guess.focalPixels / drawn.focalPixels - 1).toDouble(),
        )
        val sureness = doubleArrayOf(MOTION, MOTION, MOTION, focalSureness)
        var normal = Array(PARTS) { DoubleArray(PARTS) }
        var off = loose
        repeat(ROUNDS) {
            normal = Array(PARTS) { DoubleArray(PARTS) }
            val right = DoubleArray(PARTS)
            for (i in 0 until PARTS) {
                normal[i][i] = sureness[i]
                right[i] = sureness[i] * (wanted[i] - angles[i])
            }
            addPlaces(before, drawn, angles, pixel, off, normal, right)
            val step = solve(normal, right)
            for (i in 0 until PARTS) angles[i] += step[i]
            off = maxOf(off / 2, STRICT)
        }
        val unit = DoubleArray(PARTS).also { it[FOCAL] = 1.0 }
        return Fitted(viewOf(angles, drawn), 1 / solve(normal, unit)[FOCAL])
    }

    private fun viewOf(angles: DoubleArray, drawn: View) = View(
        Attitude.of(angles[0].toFloat(), angles[1].toFloat(), angles[2].toFloat()),
        (drawn.focalPixels * (1 + angles[FOCAL])).toFloat(),
    )

    private fun addPlaces(
        before: View,
        drawn: View,
        angles: DoubleArray,
        pixel: Double,
        off: Double,
        normal: Array<DoubleArray>,
        right: DoubleArray,
    ) {
        val now = viewOf(angles, drawn)
        val changed = Array(PARTS) { part -> viewOf(angles.copyOf().also { it[part] += STEPS[part] }, drawn) }
        val place = DoubleArray(2)
        val slopeX = DoubleArray(PARTS)
        val slopeY = DoubleArray(PARTS)
        for (i in 0 until count) {
            if (xx[i] + yy[i] <= 0) continue
            expect(fromYaw[i], fromHeight[i], before, now, drawn, place)
            val x = place[0]
            val y = place[1]
            val offX = turned(toYaw[i] - x) / pixel
            val offY = (toHeight[i] - y) / pixel
            for (part in 0 until PARTS) {
                expect(fromYaw[i], fromHeight[i], before, changed[part], drawn, place)
                slopeX[part] = turned(place[0] - x) / pixel / STEPS[part]
                slopeY[part] = (place[1] - y) / pixel / STEPS[part]
            }
            // Somebody walking or something close says something else than all others, and counts little.
            val far = (offX * offX + offY * offY) / (off * off)
            val weight = 1 / ((1 + far) * (1 + far))
            for (a in 0 until PARTS) {
                val x1 = weight * (xx[i] * slopeX[a] + xy[i] * slopeY[a])
                val y1 = weight * (xy[i] * slopeX[a] + yy[i] * slopeY[a])
                right[a] += x1 * offX + y1 * offY
                for (b in 0 until PARTS) normal[a][b] += x1 * slopeX[b] + y1 * slopeY[b]
            }
        }
    }

    /**
     * Where something should be in the new photo, which was [drawn] with one view but taken with [taken], if it is at
     * [yaw] and [height] in the photo before.
     */
    private fun expect(yaw: Double, height: Double, before: View, taken: View, drawn: View, into: DoubleArray) {
        val lens = taken.focalPixels
        into[0] = yaw
        into[1] = height
        // The photo before was drawn with a focal length that may be wrong as well.
        if (before.focalPixels != lens) through(into, before.attitude, before.attitude, before.focalPixels / lens)
        through(into, taken.attitude, drawn.attitude, lens / drawn.focalPixels)
    }

    /** From a place to the point of the photo that shows it, seen [from] one attitude, and back to a place with another. */
    private fun through(place: DoubleArray, from: Attitude, to: Attitude, scale: Float) {
        val a = from.matrix
        val b = to.matrix
        val east = sin(place[0])
        val high = place[1]
        val north = cos(place[0])
        val ahead = a[2] * east + a[5] * high + a[8] * north
        val right = (a[0] * east + a[3] * high + a[6] * north) / ahead * scale
        val up = (a[1] * east + a[4] * high + a[7] * north) / ahead * scale
        val x = b[0] * right + b[1] * up + b[2]
        val y = b[3] * right + b[4] * up + b[5]
        val z = b[6] * right + b[7] * up + b[8]
        place[0] = atan2(x, z)
        place[1] = y / sqrt(x * x + z * z)
    }

    private fun turned(radians: Double) = atan2(sin(radians), cos(radians))

    /** Solves four equations. The matrix is symmetric and never singular, because every part has some sureness. */
    private fun solve(matrix: Array<DoubleArray>, right: DoubleArray): DoubleArray {
        val m = Array(PARTS) { matrix[it].copyOf() }
        val r = right.copyOf()
        for (i in 0 until PARTS) for (row in i + 1 until PARTS) {
            val by = m[row][i] / m[i][i]
            for (k in i until PARTS) m[row][k] -= by * m[i][k]
            r[row] -= by * r[i]
        }
        for (i in PARTS - 1 downTo 0) {
            for (k in i + 1 until PARTS) r[i] -= m[i][k] * r[k]
            r[i] /= m[i][i]
        }
        return r
    }

    private companion object {
        /** Yaw, pitch and roll in degrees, and the share by which the focal length changes. */
        const val PARTS = 4
        const val FOCAL = 3
        val STEPS = doubleArrayOf(0.1, 0.1, 0.1, 0.005)
        const val ROUNDS = 8

        /** Motion data are usually off by a degree. */
        const val MOTION = 1.0

        /** Where the limit for places ends that are off, in pixels. */
        const val STRICT = 1.5
    }
}
