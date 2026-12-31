// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.core.imaging

import java.util.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CanvasTest {
    /** All areas tried one by one, for comparison. */
    private fun largest(spans: Spans): Int {
        var most = 0
        for (left in 0 until spans.size step 2) for (right in left + 2..spans.size step 2) {
            val top = (left until right).maxOf { spans.top[it] }.let { it + it % 2 }
            val bottom = (left until right).minOf { spans.bottom[it] }.let { it - it % 2 }
            most = maxOf(most, (bottom - top) * (right - left))
        }
        return most
    }

    @Test
    fun `the largest area has no gaps and even borders`() {
        val random = Random(1)
        repeat(200) {
            val size = 2 + 2 * random.nextInt(12)
            val spans = Spans(IntArray(size) { random.nextInt(12) }, IntArray(size) { 8 + random.nextInt(20) })
            val area = spans.largestArea()
            assertEquals(largest(spans), area?.let { it.width * it.height } ?: 0)
            if (area == null) return@repeat
            for (side in listOf(area.left, area.top, area.right, area.bottom)) assertEquals(0, side % 2)
            for (x in area.left until area.right) assertTrue(spans.top[x] <= area.top && area.bottom <= spans.bottom[x])
        }
        assertNull(Spans(10).largestArea())
    }

    @Test
    fun `borders are found and made narrower`() {
        // A slanted shape: column x is known from row x until row 10.
        val known = ByteArray(8 * 12) { i -> if (i % 8 in 1..6 && i / 8 in i % 8 until 10) 1 else 0 }
        val spans = Spans.of(known, 8, 12)
        assertEquals(1, spans.first())
        assertEquals(7, spans.end())
        assertEquals(listOf(1, 2, 3, 4, 5, 6), (1..6).map { spans.top[it] })
        assertTrue((1..6).all { spans.bottom[it] == 10 })
        val less = spans.without(1)
        assertEquals(2, less.first())
        assertEquals(6, less.end())
        assertEquals(listOf(4, 5, 6, 7), (2..5).map { less.top[it] })
        assertTrue((2..5).all { less.bottom[it] == 9 })
    }

    @Test
    fun `what does not fit onto another canvas is cut off`() {
        val piece = Canvas(
            left = 4, width = 4, height = 2,
            ByteArray(8) { it.toByte() }, byteArrayOf(1, 2), byteArrayOf(3, 4), Spans(IntArray(4), IntArray(4) { 2 }),
        )
        val moved = piece.onto(6, 6)
        assertEquals(listOf<Byte>(2, 3, 0, 0, 0, 0, 6, 7, 0, 0, 0, 0), moved.luma.toList())
        assertEquals(listOf<Byte>(2, 0, 0), moved.u.toList())
        assertEquals(6, moved.from)
        assertEquals(8, moved.to)
    }
}
