// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.core.media

import io.github.loupgarou911xd.camera.core.settings.PixelSize
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StraightenerTest {
    private val sizes = listOf(PixelSize(4000, 3000), PixelSize(3000, 4000), PixelSize(1920, 1080), PixelSize(1000, 1000))
    private val angles = listOf(1f, 5f, 15f).flatMap { listOf(it, -it) }

    @Test
    fun `the crop keeps the shape`() {
        for (size in sizes) for (angle in angles) {
            val crop = straightCrop(size.width, size.height, angle)
            assertEquals("$size $angle", crop.height.toDouble() * size.width / size.height, crop.width.toDouble(), 1.5)
        }
    }

    /** True if a centred picture of this size has all its corners inside the turned one. */
    private fun fits(width: Int, height: Int, turned: PixelSize, degrees: Float): Boolean {
        val angle = Math.toRadians(degrees.toDouble())
        return listOf(-1, 1).all { side ->
            val x = width / 2.0
            val y = side * height / 2.0
            abs(x * cos(angle) + y * sin(angle)) <= turned.width / 2.0 + 1e-6 &&
                abs(y * cos(angle) - x * sin(angle)) <= turned.height / 2.0 + 1e-6
        }
    }

    @Test
    fun `the crop is as large as the turned picture allows`() {
        for (size in sizes) for (angle in angles) {
            val crop = straightCrop(size.width, size.height, angle)
            assertTrue("$size $angle $crop", fits(crop.width, crop.height, size, angle))
            assertFalse("$size $angle $crop", fits(crop.width + 3, crop.height + 3, size, angle))
        }
    }

    @Test
    fun `only noticeable tilts within reach are straightened`() {
        for (tilt in listOf(0f, 0.29f, -0.29f, 15.1f, -15.1f, 90f)) assertFalse("$tilt", canStraighten(tilt))
        for (tilt in listOf(0.3f, -0.3f, 5f, 15f, -15f)) assertTrue("$tilt", canStraighten(tilt))
    }
}
