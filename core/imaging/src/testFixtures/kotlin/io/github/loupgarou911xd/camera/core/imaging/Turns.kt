// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.core.imaging

import java.nio.ByteBuffer
import java.util.Random
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/**
 * Drawn surroundings of a camera that turns, known in every direction: soft texture, dark [posts] from top to
 * bottom, a bright level line at each pitch of [lines], and an area without posts and texture, with even sky above the
 * horizon and even wall below it. [viewDegrees] is the angle of view across [width], and [texture] the strength of the
 * texture. All angles are in degrees.
 */
class Turns(
    val width: Int = 640,
    val height: Int = 480,
    val viewDegrees: Double = 60.0,
    val lines: List<Double> = listOf(0.0),
    val texture: Double = 1.0,
    val hasPosts: Boolean = true,
) {
    val focalPixels = width / 2 / tan(Math.toRadians(viewDegrees / 2))

    /** The yaw of the middle of each post. Their distances differ, so that none is mistaken for its neighbour. */
    val posts = (0 until 24).map { -172.0 + it * 15 + 8 * (corner(it, 7, 24) - 0.5) }
        .filter { hasPosts && (it + POST < PLAIN.start || it - POST > PLAIN.endInclusive) }

    /** Brightness in a direction, without a walker or a near object. */
    fun trueLuma(yaw: Double, pitch: Double): Double {
        val around = around(yaw)
        if (lines.any { abs(pitch - it) < LINE / 2 }) return 235.0
        if (around in PLAIN) return if (pitch > 0) SKY else WALL
        val post = posts.indexOfFirst { abs(around - it) < POST / 2 }
        if (post >= 0) return 14.0 + 4 * (post % 5)
        val soft = 50 * noise(around, pitch, 6.0) + 30 * noise(around, pitch + 200, 2.0) + 20 * noise(around, pitch + 400, 0.75)
        return 105 + (soft - 50) * texture
    }

    fun trueU(yaw: Double, pitch: Double) = around(yaw).let { if (it in PLAIN) 140.0 else 108 + 40 * noise(it, pitch + 600, 9.0) }

    fun trueV(yaw: Double, pitch: Double) = around(yaw).let { if (it in PLAIN) 116.0 else 108 + 40 * noise(it, pitch + 800, 8.0) }

    /**
     * What the camera sees. [noise] is as in [Scenes], and differs between attitudes. [darkCorners] is the share of
     * light that the corners lose. [walker] is the yaw of somebody far away, who stands still unless the next shot
     * gets another yaw. [near] is the yaw of an object so close that it moves against the background from shot to
     * shot, because the camera is held in front of the body and so moves while it turns. A camera that looks
     * straight at the object sees it at that yaw. Both carry their own texture along, but have the colour of what is
     * behind them.
     */
    fun shot(
        attitude: Attitude,
        noise: Double = 0.0,
        darkCorners: Double = 0.0,
        walker: Double? = null,
        near: Double? = null,
    ): YuvPicture {
        val random = Random(attitude.matrix.contentHashCode().toLong())
        val seenNear = near?.let { seen(it, attitude.yaw.toDouble()) }
        val stride = width + 32
        val luma = ByteBuffer.allocate(stride * height)
        val colour = ByteBuffer.allocate(stride * height / 2)
        val m = DoubleArray(9) { attitude.matrix[it].toDouble() }

        /** Calls [what] with the yaw and pitch at a place in the picture, where pixel 0 has its middle at 0. */
        fun at(x: Double, y: Double, what: (Double, Double) -> Double): Double {
            val right = (x - (width - 1) / 2.0) / focalPixels
            val up = ((height - 1) / 2.0 - y) / focalPixels
            val east = m[0] * right + m[1] * up + m[2]
            val high = m[3] * right + m[4] * up + m[5]
            val north = m[6] * right + m[7] * up + m[8]
            return what(atan2(east, north) * DEGREES, atan(high / sqrt(east * east + north * north)) * DEGREES)
        }

        val seen = { yaw: Double, pitch: Double -> luma(yaw, pitch, walker, seenNear) }
        val corner = hypot(width / 2.0, height / 2.0)
        for (y in 0 until height) for (x in 0 until width) {
            var sum = 0.0
            for (oy in OFFSETS) for (ox in OFFSETS) sum += at(x + ox, y + oy, seen)
            val out = hypot(x - (width - 1) / 2.0, y - (height - 1) / 2.0) / corner
            val level = sum / 4 * (1 - darkCorners * out * out)
            luma.put(y * stride + x, level.withNoise(noise, level, random))
        }
        for (y in 0 until height / 2) for (x in 0 until width / 2) {
            val i = y * stride + x * 2
            colour.put(i, at(x * 2 + 0.5, y * 2 + 0.5, ::trueU).withNoise(noise * 0.6, 128.0, random))
            colour.put(i + 1, at(x * 2 + 0.5, y * 2 + 0.5, ::trueV).withNoise(noise * 0.6, 128.0, random))
        }
        val v = colour.duplicate().apply { position(1) }.slice()
        return YuvPicture(width, height, luma, stride, colour, v, stride, 2)
    }

    /** Like [trueLuma], with a walker at the yaw [walker] and a near object that appears at the yaw [near]. */
    fun luma(yaw: Double, pitch: Double, walker: Double?, near: Double?): Double {
        if (near != null && pitch < NEAR_TOP) {
            val across = around(yaw - near)
            if (abs(across) < NEAR / 2) return 50 + 80 * noise(across, pitch + 1000, 1.0)
        }
        if (walker != null && pitch < WALKER_TOP) {
            val across = around(yaw - walker)
            if (abs(across) < WALKER / 2) return 30 + 30 * noise(across, pitch + 1200, 1.0)
        }
        return trueLuma(yaw, pitch)
    }

    /** Where a near object appears to a camera that has turned to [yaw]. */
    private fun seen(near: Double, yaw: Double): Double {
        val n = near / DEGREES
        val c = yaw / DEGREES
        return atan2(sin(n) - ARM * sin(c), cos(n) - ARM * cos(c)) * DEGREES
    }

    private fun Double.withNoise(scale: Double, level: Double, random: Random): Byte =
        Math.round(if (scale == 0.0) this else this + random.nextGaussian() * Scenes.deviation(level) * scale)
            .toInt().coerceIn(0, 255).toByte()

    private fun around(yaw: Double) = yaw - 360 * floor((yaw + 180) / 360)

    /** Smooth random values from 0 to 1 that change every [cell] degrees and meet again after a full circle. */
    private fun noise(yaw: Double, pitch: Double, cell: Double): Double {
        val count = Math.round(360 / cell).toInt()
        val x = (yaw + 180) / cell
        val y = pitch / cell
        val column = floor(x).toInt()
        val row = floor(y).toInt()
        val fx = (x - column).let { it * it * (3 - 2 * it) }
        val fy = (y - row).let { it * it * (3 - 2 * it) }
        val top = corner(column, row, count) * (1 - fx) + corner(column + 1, row, count) * fx
        val bottom = corner(column, row + 1, count) * (1 - fx) + corner(column + 1, row + 1, count) * fx
        return top * (1 - fy) + bottom * fy
    }

    private fun corner(column: Int, row: Int, count: Int): Double {
        var h = column.mod(count) * 374_761_393L + row * 668_265_263L
        h = (h xor (h ushr 13)) * 1_274_126_177
        return ((h xor (h ushr 16)) and 0xFFFF) / 65_535.0
    }

    companion object {
        /** The yaws where there is only sky and wall. */
        val PLAIN = 60.0..120.0
        const val SKY = 190.0
        const val WALL = 120.0

        /** How wide a post, the level line, a walker and a near object are, and how high the last two reach. */
        const val POST = 1.0
        const val LINE = 1.0
        const val WALKER = 5.0
        const val WALKER_TOP = 8.0
        const val NEAR = 8.0
        const val NEAR_TOP = -4.0

        /** How far the camera is from the middle of the turn, as a share of the distance to a near object. */
        private const val ARM = 1 / 15.0
        private const val DEGREES = 180 / PI
        private val OFFSETS = doubleArrayOf(-0.25, 0.25)
    }
}
