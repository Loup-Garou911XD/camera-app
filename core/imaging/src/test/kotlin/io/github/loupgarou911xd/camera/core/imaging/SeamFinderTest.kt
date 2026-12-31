// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.core.imaging

import java.util.Random
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SeamFinderTest {
    @Test
    fun `goes around what differs`() {
        // A block that leaves a way only at the left, below it one that leaves a way only at the right.
        val cost = FloatArray(WIDTH * HEIGHT) { i ->
            val x = i % WIDTH
            val y = i / WIDTH
            if (y in 20..30 && x >= 5 || y in 70..80 && x < WIDTH - 5) 50f else 1f
        }
        val seam = SeamFinder.find(WIDTH, HEIGHT, cost)
        assertEquals(HEIGHT, seam.size)
        for ((y, x) in seam.withIndex()) assertEquals("Row $y, column $x", 1f, cost[y * WIDTH + x], 0f)
    }

    @Test
    fun `is unbroken from top to bottom`() {
        val random = Random(1)
        for ((width, height) in listOf(WIDTH to HEIGHT, 1 to 9, 2 to 50, 30 to 1)) {
            val seam = SeamFinder.find(width, height, FloatArray(width * height) { random.nextFloat() * 100 })
            assertEquals(height, seam.size)
            assertTrue(seam.all { it in 0 until width })
            for (y in 1 until height) assertTrue("Row $y", abs(seam[y] - seam[y - 1]) <= 1)
        }
        // It uses its freedom, or it would be a straight line.
        val cost = FloatArray(WIDTH * HEIGHT) { if (it % WIDTH == it / WIDTH % 40) 0f else 1f }
        assertTrue(SeamFinder.find(WIDTH, HEIGHT, cost).distinct().size > 20)
    }

    private companion object {
        const val WIDTH = 40
        const val HEIGHT = 100
    }
}
