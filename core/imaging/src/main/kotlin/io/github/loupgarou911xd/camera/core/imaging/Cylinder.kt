// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.core.imaging

import java.nio.ByteBuffer
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/**
 * The inside of an upright cylinder around the camera, on which a panorama is drawn. Upright lines stay upright on
 * it, and a level horizon is a straight row.
 *
 * The middle of column `c` is at a yaw of `c / pixelsPerRadian`, so column 0 is at a yaw of 0 and columns further
 * left are negative. Rows go down from 0, and halfway between the first and the last one is the [pitch] in degrees.
 * The height above the horizon, `tan(pitch) * pixelsPerRadian`, grows evenly from row to row. [height] is even.
 */
class Cylinder(val pixelsPerRadian: Float, val height: Int, val pitch: Float) {
    init {
        require(pixelsPerRadian > 0 && height > 0 && height % 2 == 0)
    }

    /**
     * Draws a photo onto the cylinder. The [picture] is as the sensor stores it, [attitude] belongs to it as it is,
     * and [focalPixels] is the focal length in its pixels.
     *
     * The piece lies around the yaw of the [attitude], which jumps from 180 to -180 degrees. For a turn that passes
     * there, count the yaw from another direction, such as that of the first photo with [Attitude.turned].
     *
     * The photo should not look up or down by more than 45 degrees. Beyond that a piece gets ever wider, up to a full
     * circle, and takes a lot of memory.
     */
    suspend fun project(picture: YuvPicture, focalPixels: Float, attitude: Attitude): Piece {
        val columns = columnsOf(picture, focalPixels, attitude)
        val left = columns.first
        val width = columns.last - left + 1
        val piece = Piece(
            left = left,
            luma = Luma(width, height, ByteArray(width * height)),
            u = ByteArray(width / 2 * (height / 2)) { NO_COLOUR },
            v = ByteArray(width / 2 * (height / 2)) { NO_COLOUR },
            known = ByteArray(width * height),
        )
        val brightness = Rays(attitude, focalPixels, width) { left + it.toDouble() }
        // A colour value belongs to the middle of two by two pixels.
        val colour = Rays(attitude, focalPixels, width / 2) { left + it * 2 + 0.5 }
        inRows(height / 2) { rows ->
            for (row in rows) {
                drawLuma(picture, brightness, row * 2, piece)
                drawLuma(picture, brightness, row * 2 + 1, piece)
                drawColour(picture, colour, row, piece)
            }
        }
        return piece
    }

    /** The height above the horizon at a [row], for something at a distance of 1. */
    internal fun heightAt(row: Double) = tan(Math.toRadians(pitch.toDouble())) + ((height - 1) / 2.0 - row) / pixelsPerRadian

    /**
     * Where the photo is looked at for each column of the cylinder. A direction in the room becomes one in the picture
     * (right, up, ahead), of which the part that depends on the column is worked out once for all rows.
     */
    private inner class Rays(attitude: Attitude, private val focalPixels: Float, count: Int, place: (Int) -> Double) {
        private val m = attitude.matrix
        val right = FloatArray(count)
        val up = FloatArray(count)
        val ahead = FloatArray(count)

        init {
            for (i in 0 until count) {
                val yaw = place(i) / pixelsPerRadian
                val east = sin(yaw)
                val north = cos(yaw)
                right[i] = ((m[0] * east + m[6] * north) * focalPixels).toFloat()
                up[i] = ((m[1] * east + m[7] * north) * focalPixels).toFloat()
                ahead[i] = (m[2] * east + m[8] * north).toFloat()
            }
        }

        /** What a [row] adds to [right], [up] and [ahead]. */
        fun rightOf(row: Double) = (m[3] * heightAt(row) * focalPixels).toFloat()

        fun upOf(row: Double) = (m[4] * heightAt(row) * focalPixels).toFloat()

        fun aheadOf(row: Double) = (m[5] * heightAt(row)).toFloat()
    }

    private fun drawLuma(picture: YuvPicture, rays: Rays, row: Int, piece: Piece) {
        val width = piece.luma.width
        val data = piece.luma.data
        val known = piece.known
        val lastX = picture.width - 1
        val lastY = picture.height - 1
        val middleX = lastX / 2f
        val middleY = lastY / 2f
        val rowRight = rays.rightOf(row.toDouble())
        val rowUp = rays.upOf(row.toDouble())
        val rowAhead = rays.aheadOf(row.toDouble())
        val start = row * width
        for (i in 0 until width) {
            val ahead = rays.ahead[i] + rowAhead
            if (ahead <= 0) continue
            val x = middleX + (rays.right[i] + rowRight) / ahead
            val y = middleY - (rays.up[i] + rowUp) / ahead
            if (x >= 0 && x <= lastX && y >= 0 && y <= lastY) {
                data[start + i] = picture.y.between(x, y, lastX, lastY, picture.yStride, 1)
                known[start + i] = 1
            }
        }
    }

    /** Draws the colour of every place where at least one of its four pixels is known. */
    private fun drawColour(picture: YuvPicture, rays: Rays, row: Int, piece: Piece) {
        val width = piece.luma.width
        val known = piece.known
        val lastX = picture.width / 2 - 1
        val lastY = picture.height / 2 - 1
        val middleX = lastX / 2f
        val middleY = lastY / 2f
        val middle = row * 2 + 0.5
        // Half the size also halves the distance from the middle of the picture.
        val rowRight = rays.rightOf(middle)
        val rowUp = rays.upOf(middle)
        val rowAhead = rays.aheadOf(middle)
        val start = row * (width / 2)
        for (i in 0 until width / 2) {
            val top = row * 2 * width + i * 2
            val bottom = top + width
            if (known[top] + known[top + 1] + known[bottom] + known[bottom + 1] == 0) continue
            val ahead = (rays.ahead[i] + rowAhead) * 2
            if (ahead <= 0) continue
            val x = (middleX + (rays.right[i] + rowRight) / ahead).coerceIn(0f, lastX.toFloat())
            val y = (middleY - (rays.up[i] + rowUp) / ahead).coerceIn(0f, lastY.toFloat())
            piece.u[start + i] = picture.u.between(x, y, lastX, lastY, picture.uvStride, picture.uvPixelStride)
            piece.v[start + i] = picture.v.between(x, y, lastX, lastY, picture.uvStride, picture.uvPixelStride)
        }
    }

    /** The value between the four around ([x], [y]), weighted by how near they are. */
    private fun ByteBuffer.between(x: Float, y: Float, lastX: Int, lastY: Int, stride: Int, pixelStride: Int): Byte {
        val column = x.toInt()
        val row = y.toInt()
        val fx = x - column
        val fy = y - row
        val here = row * stride + column * pixelStride
        val aside = if (column < lastX) pixelStride else 0
        val below = here + if (row < lastY) stride else 0
        val top = (get(here).toInt() and 0xFF) * (1 - fx) + (get(here + aside).toInt() and 0xFF) * fx
        val bottom = (get(below).toInt() and 0xFF) * (1 - fx) + (get(below + aside).toInt() and 0xFF) * fx
        return (top * (1 - fy) + bottom * fy + 0.5f).toInt().toByte()
    }

    /** From an even column to an odd one, so that the colours of all pieces lie on the same places. */
    private fun columnsOf(picture: YuvPicture, focalPixels: Float, attitude: Attitude): IntRange {
        val m = attitude.matrix
        val besides = (picture.width - 1) / 2.0 / focalPixels
        val above = (picture.height - 1) / 2.0 / focalPixels
        val yaw = Math.toRadians(attitude.yaw.toDouble())
        var from = 0.0
        var to = 0.0
        // Along a straight line in the picture the yaw only grows or only shrinks, so the corners reach furthest.
        for (right in doubleArrayOf(-besides, besides)) for (up in doubleArrayOf(-above, above)) {
            val east = m[0] * right + m[1] * up + m[2]
            val north = m[6] * right + m[7] * up + m[8]
            // Compared with the middle of the picture, from -180 to 180 degrees.
            val turn = atan2(east * cos(yaw) - north * sin(yaw), north * cos(yaw) + east * sin(yaw))
            from = minOf(from, turn)
            to = maxOf(to, turn)
        }
        // Straight up or down is in the picture, and with it every yaw.
        if (abs(m[3]) <= besides * abs(m[5]) && abs(m[4]) <= above * abs(m[5])) {
            from = -PI
            to = PI
        }
        val first = floor((yaw + from) * pixelsPerRadian).toInt()
        val last = ceil((yaw + to) * pixelsPerRadian).toInt()
        return first - first.mod(2)..last + 1 - last.mod(2)
    }

    companion object {
        /** Middle grey for places without colour. */
        private const val NO_COLOUR: Byte = -128

        /** Rows further up or down than this, in degrees, would take most of the pixels and show little. */
        private const val STEEPEST = 75.0

        /**
         * The largest cylinder on which 180 degrees, from the outer edge of the first photo to that of the last, have at
         * most [mostPixels], and no pixel is smaller than in the middle of a photo.
         *
         * [width] and [height] are those of a photo, in either order. [isUpright] says how the phone is held: the long
         * side of the photo then goes up. [pitch] is where the photos look. The rows cover the middle of such a photo
         * from edge to edge, so the pitch of the cylinder differs a little from it.
         */
        fun sizeFor(
            focalPixels: Float,
            width: Int,
            height: Int,
            isUpright: Boolean,
            mostPixels: Int,
            pitch: Float = 0f,
        ): Cylinder {
            val upwards = if (isUpright) maxOf(width, height) else minOf(width, height)
            val half = Math.toDegrees(atan(upwards / 2.0 / focalPixels))
            val top = tan(Math.toRadians((pitch + half).coerceIn(-STEEPEST, STEEPEST)))
            val bottom = tan(Math.toRadians((pitch - half).coerceIn(-STEEPEST, STEEPEST)))
            // Two pixels less, because pieces start and end at whole pairs of columns.
            val fitting = sqrt(mostPixels / (PI * (top - bottom))) - 2
            val scale = minOf(focalPixels.toDouble(), fitting)
            // A tiny bit more, so that a photo at its own scale keeps all its rows.
            val rows = ((top - bottom) * scale + 0.01).toInt() / 2 * 2
            return Cylinder(scale.toFloat(), rows, Math.toDegrees(atan((top + bottom) / 2)).toFloat())
        }
    }
}

/**
 * A photo on a [Cylinder], of the same height as it. [left] is the cylinder's column of the first column here and
 * always even, and so is the width. [u] and [v] have half the width and half the height of [luma], without padding:
 * the value at (x, y) belongs to the two by two pixels from (2x, 2y), on the same places for all pieces. [known] has
 * one value for each pixel of [luma]: 0 where the photo does not reach, else 1. Colour is known where at least one of
 * its four pixels is. What is not known is black, with middle grey as colour.
 */
class Piece(val left: Int, val luma: Luma, val u: ByteArray, val v: ByteArray, val known: ByteArray)
