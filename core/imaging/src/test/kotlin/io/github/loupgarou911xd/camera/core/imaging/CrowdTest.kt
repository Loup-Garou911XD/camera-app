// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.core.imaging

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CrowdTest {
    private fun luma(value: (Int, Int) -> Int) =
        Luma(96, 64, ByteArray(96 * 64) { value(it % 96, it / 96).toByte() })

    @Test
    fun `the highest columns next to each other are found`() {
        val values = FloatArray(40) { if (it in 20..23) 1f else 0.1f }
        val highest = Crowd.highest(values, 16, 500f)
        assertEquals(13, highest.count())
        assertTrue("$highest", 20 in highest && 23 in highest)
    }

    @Test
    fun `never more than a part of all columns is left out`() =
        assertEquals(6, Crowd.highest(FloatArray(10) { 1f }, 16, 1000f).count())

    @Test
    fun `without somebody the surroundings go on`() {
        // A level line, and somebody in front of it.
        fun scene(x: Int, y: Int) = if (y in 20..25) 220 else 100
        val calm = Crowd.without(30..60, luma { x, y -> if (x in 35..55) 20 else scene(x, y) })
        for (y in 0 until 64) for (x in 0 until 96) assertEquals(scene(x, y), calm.data[y * 96 + x].toInt() and 0xFF)
    }

    @Test
    fun `somebody at the border is replaced by the other side`() {
        for (columns in listOf(-8..30, 70..104)) {
            val calm = Crowd.without(columns, luma { x, _ -> if (x in columns) 20 else 100 })
            assertTrue(calm.data.all { it.toInt() == 100 })
        }
    }
}
