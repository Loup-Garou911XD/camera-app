// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.core.imaging

import java.nio.ByteBuffer
import java.util.Random
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt

/** How the phone was held for one shot, compared with the first: moved in pixels and turned in degrees. */
data class Pose(val dx: Double = 0.0, val dy: Double = 0.0, val degrees: Double = 0.0)

/**
 * A disc that is brighter than what is behind it, or as bright if [brightness] is null, and redder by [tint]. With less
 * [strength] than 1, what is behind it shines through, and it fades out over [soft] pixels at its edge.
 */
data class Disc(
    val x: Double,
    val y: Double,
    val radius: Double,
    val brightness: Double? = 170.0,
    val tint: Double = 0.0,
    val strength: Double = 1.0,
    val soft: Double = 0.0,
) {
    fun covers(x: Double, y: Double) = hypot(x - this.x, y - this.y) < radius

    /** How much of what is behind it a place hides, from 0 to 1. */
    fun hides(x: Double, y: Double) = when {
        !covers(x, y) -> 0.0
        soft == 0.0 -> strength
        else -> strength * minOf((radius - hypot(x - this.x, y - this.y)) / soft, 1.0)
    }
}

/**
 * A drawn night scene whose true content is known everywhere: soft texture with some hard edges, a dark sky
 * without any structure at the top left, and light noise as after high ISO.
 */
class Scenes(val width: Int = 640, val height: Int = 480, private val brightness: Double = 1.0) {
    /** The size of the dark sky, which has nothing to compare. */
    val skyWidth = width * 0.35
    val skyHeight = height * 0.4

    /** Brightness at a place in the scene, which goes on beyond the picture. */
    fun luma(x: Double, y: Double, disc: Disc? = null): Double {
        val hidden = if (disc?.brightness != null) disc.hides(x, y) else 0.0
        if (hidden > 0) return disc!!.brightness!! * brightness * hidden + luma(x, y) * (1 - hidden)
        if (x < skyWidth && y < skyHeight) return SKY * brightness
        val soft = 45 * noise(x / 60, y / 60) + 30 * noise(x / 17 + 100, y / 17) + 18 * noise(x / 6, y / 6 + 50)
        val edge = if (floor(x / 83).toInt() + floor(y / 71).toInt() and 1 == 0) 25.0 else 0.0
        return (25 + soft + edge) * brightness
    }

    fun u(x: Double, y: Double) = 128 + 30 * (noise(x / 90 + 7, y / 90) - 0.5)

    fun v(x: Double, y: Double, disc: Disc? = null) =
        128 + 40 * (noise(x / 80, y / 80 + 31) - 0.5) + if (disc != null) disc.tint * disc.hides(x, y) else 0.0

    /** Where the content at ([x], [y]) of the first shot is in a shot with this pose. */
    fun moved(x: Double, y: Double, pose: Pose): Pair<Double, Double> {
        val a = Math.toRadians(pose.degrees)
        val cx = x - width / 2.0
        val cy = y - height / 2.0
        return (cx * cos(a) - cy * sin(a) + width / 2.0 + pose.dx) to (cx * sin(a) + cy * cos(a) + height / 2.0 + pose.dy)
    }

    private fun original(x: Double, y: Double, pose: Pose): Pair<Double, Double> {
        val a = Math.toRadians(-pose.degrees)
        val cx = x - width / 2.0 - pose.dx
        val cy = y - height / 2.0 - pose.dy
        return (cx * cos(a) - cy * sin(a) + width / 2.0) to (cx * sin(a) + cy * cos(a) + height / 2.0)
    }

    /**
     * [noise] scales the noise; 1 is about ISO 3200, 0 is none. [smear] is how far the phone moved to the side
     * during the shot. [colourNoise] is the noise of colour as a share of the noise of brightness.
     */
    fun shot(
        pose: Pose = Pose(),
        noise: Double = 1.0,
        seed: Long = 0,
        disc: Disc? = null,
        smear: Double = 0.0,
        colourNoise: Double = 0.6,
    ): YuvPicture {
        val random = Random(seed)
        val stride = width + 32
        val luma = ByteBuffer.allocate(stride * height)
        val colour = ByteBuffer.allocate(stride * height / 2)
        for (y in 0 until height) for (x in 0 until width) {
            val (sx, sy) = original(x.toDouble(), y.toDouble(), pose)
            // Four samples, so that edges are as soft as a lens makes them.
            var sum = 0.0
            val steps = if (smear == 0.0) 1 else 5
            for (step in 0 until steps) {
                val along = if (steps == 1) 0.0 else (step / (steps - 1.0) - 0.5) * smear
                for (oy in OFFSETS) for (ox in OFFSETS) sum += luma(sx + ox + along, sy + oy, disc)
            }
            luma.put(y * stride + x, (sum / (4 * steps)).withNoise(noise, random))
        }
        for (y in 0 until height / 2) for (x in 0 until width / 2) {
            val (sx, sy) = original(x * 2 + 0.5, y * 2 + 0.5, pose)
            colour.put(y * stride + x * 2, u(sx, sy).withNoise(noise * colourNoise, random))
            colour.put(y * stride + x * 2 + 1, v(sx, sy, disc).withNoise(noise * colourNoise, random))
        }
        val v = colour.duplicate().apply { position(1) }.slice()
        return YuvPicture(width, height, luma, stride, colour, v, stride, 2)
    }

    private fun Double.withNoise(scale: Double, random: Random): Byte =
        Math.round(this + random.nextGaussian() * deviation(this) * scale).toInt().coerceIn(0, 255).toByte()

    /** Smooth random values from 0 to 1. */
    private fun noise(x: Double, y: Double): Double {
        val x0 = floor(x)
        val y0 = floor(y)
        val fx = (x - x0).let { it * it * (3 - 2 * it) }
        val fy = (y - y0).let { it * it * (3 - 2 * it) }
        fun corner(ix: Double, iy: Double): Double {
            var h = ix.toLong() * 374_761_393 + iy.toLong() * 668_265_263
            h = (h xor (h ushr 13)) * 1_274_126_177
            return ((h xor (h ushr 16)) and 0xFFFF) / 65_535.0
        }
        val top = corner(x0, y0) * (1 - fx) + corner(x0 + 1, y0) * fx
        val bottom = corner(x0, y0 + 1) * (1 - fx) + corner(x0 + 1, y0 + 1) * fx
        return top * (1 - fy) + bottom * fy
    }

    companion object {
        private const val SKY = 12.0
        private val OFFSETS = doubleArrayOf(-0.25, 0.25)

        /** The true noise at a brightness, for noise scale 1. */
        fun deviation(luma: Double) = sqrt(9 + 0.7 * luma)
    }
}
