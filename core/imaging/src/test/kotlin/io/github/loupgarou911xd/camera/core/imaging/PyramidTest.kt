// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.core.imaging

import java.nio.ByteBuffer
import java.util.Collections
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PyramidTest {
    /** Rows end in padding that must never be read as picture. */
    private fun picture(width: Int, height: Int, luma: (Int, Int) -> Int): YuvPicture {
        val stride = width + 16
        val y = ByteBuffer.allocate(stride * height)
        for (i in 0 until y.capacity()) {
            y.put(i, if (i % stride < width) luma(i % stride, i / stride).toByte() else 99)
        }
        val colour = ByteBuffer.allocate(stride * height / 2)
        return YuvPicture(width, height, y, stride, colour, colour, stride, 2)
    }

    @Test
    fun `each level has half the width and height`() = runBlocking {
        val pyramid = Pyramid.of(picture(64, 48) { _, _ -> 0 })
        assertEquals(listOf(64 to 48, 32 to 24, 16 to 12), pyramid.levels.map { it.width to it.height })
        assertEquals(5, Pyramid.of(picture(1024, 768) { _, _ -> 0 }).levels.size)
    }

    @Test
    fun `grey stays the same grey and padding is left out`() = runBlocking {
        for (level in Pyramid.of(picture(64, 48) { _, _ -> 200 }).levels) {
            assertTrue(level.data.all { it == 200.toByte() })
        }
    }

    @Test
    fun `a smaller level is the average of the one below`() = runBlocking {
        val levels = Pyramid.of(picture(64, 48) { x, y -> if ((x + y) % 2 == 0) 100 else 200 }).levels
        assertTrue(levels[1].data.all { it == 150.toByte() })
    }

    @Test
    fun `brightness alone gives the same pyramid`() = runBlocking {
        val expected = Pyramid.of(picture(64, 48) { x, y -> x * 3 + y })
        val actual = Pyramid.of(Luma(64, 48, ByteArray(64 * 48) { (it % 64 * 3 + it / 64).toByte() }))
        assertEquals(expected.levels.size, actual.levels.size)
        for ((e, a) in expected.levels.zip(actual.levels)) assertTrue(e.data.contentEquals(a.data))
    }

    @Test
    fun `all rows are handled exactly once`() = runBlocking {
        for (height in listOf(1, 7, 64, 1_001)) {
            val rows = Collections.synchronizedList(mutableListOf<Int>())
            inRows(height) { rows += it }
            assertEquals((0 until height).toList(), rows.sorted())
        }
    }
}
