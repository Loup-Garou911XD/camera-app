// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.core.imaging

import java.nio.ByteBuffer
import java.util.Random
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * A drawn dark room with a window far too bright for an ordinary photo. Its light is known everywhere: 1 is what
 * an ordinary photo shows as white. Without [hasWindow], nothing in it is bright. Without [hasClouds], the window is one even area.
 */
class Room(
    val width: Int = 640,
    val height: Int = 480,
    private val hasWindow: Boolean = true,
    private val hasClouds: Boolean = true,
    /** The light of the window without clouds. */
    private val glass: Double = 4.5,
    /** Whether the camera uses the sRGB curve, as most do, or a plain power. */
    private val isSrgb: Boolean = true,
    /** The light of even areas side by side below the window and the wall, instead of furniture. */
    private val tones: List<Double> = emptyList(),
) {
    val window = 400..559
    val windowRows = 90..329

    /** A smooth wall that gets evenly brighter to the right, from level 12 to 40 in an ordinary photo. */
    val wall = 40..359
    val wallRows = 60..219

    val toneRows = 340..469

    /** The middle of an area of [tones], far from its neighbours. */
    fun tone(number: Int) = (width / tones.size).let { it * number + it / 4..it * number + it * 3 / 4 }

    fun isWindow(x: Int, y: Int) = hasWindow && x in window && y in windowRows

    /** [walker] is the left edge of somebody who stands in front of everything. */
    fun light(x: Double, y: Double, walker: Double? = null): Double {
        if (walker != null && x >= walker && x < walker + WALKER && y >= 130) return shown(28 + 6 * sin(y / 7))
        if (hasWindow && x >= window.first && x < window.last + 1 && y >= windowRows.first && y < windowRows.last + 1) {
            if (!hasClouds) return glass
            // Clouds and the bars of the window.
            if ((x - window.first) % 80 < 5) return shown(30.0)
            return 4.5 + 1.8 * sin(x / 19) * sin(y / 23) + 0.7 * sin(x / 5 + y / 7)
        }
        if (y < 240) return shown(12 + 28 * ((x - wall.first) / (wall.last + 1 - wall.first)).coerceIn(0.0, 1.0))
        if (tones.isNotEmpty() && y >= toneRows.first) return tones[(x * tones.size / width).toInt().coerceIn(tones.indices)]
        // Furniture with texture, up to a middle grey.
        return shown(45 + 25 * sin(x / 31) * sin(y / 17) + 10 * sin(x / 3) * sin(y / 4))
    }

    /** The light of a [level] from 0 to 255 in an ordinary photo. */
    private fun shown(level: Double) = (level / 255).let {
        if (!isSrgb) it.pow(GAMMA) else if (it <= 0.04045) it / 12.92 else ((it + 0.055) / 1.055).pow(2.4)
    }

    private fun level(light: Double) = 255 * light.coerceIn(0.0, 1.0).let {
        if (!isSrgb) it.pow(1 / GAMMA) else if (it <= 0.0031308) it * 12.92 else 1.055 * it.pow(1 / 2.4) - 0.055
    }

    /** What a camera delivers with [stopsDarker] less light. [noise] is the noise of a middle grey in levels. */
    fun shot(stopsDarker: Int, noise: Double, seed: Long = 0, dx: Double = 0.0, dy: Double = 0.0, walker: Double? = null): YuvPicture {
        val random = Random(seed)
        val share = 0.5.pow(stopsDarker)
        val luma = ByteBuffer.allocate(width * height)
        val colour = ByteBuffer.allocate(width * height / 2)
        for (y in 0 until height) for (x in 0 until width) {
            var light = 0.0
            for (oy in OFFSETS) for (ox in OFFSETS) light += light(x + ox - dx, y + oy - dy, walker) / 4
            val level = level(light * share)
            luma.put(y * width + x, (level + random.nextGaussian() * noise * sqrt((level + 20) / 148)).toByteLevel())
        }
        for (i in 0 until width * height / 2) colour.put(i, (128 + random.nextGaussian() * noise * 0.6).toByteLevel())
        val v = colour.duplicate().apply { position(1) }.slice()
        return YuvPicture(width, height, luma, width, colour, v, width, 2)
    }

    private fun Double.toByteLevel() = Math.round(this).toInt().coerceIn(0, 255).toByte()

    companion object {
        const val GAMMA = 2.2
        const val WALKER = 60.0
        private val OFFSETS = doubleArrayOf(-0.25, 0.25)
    }
}
