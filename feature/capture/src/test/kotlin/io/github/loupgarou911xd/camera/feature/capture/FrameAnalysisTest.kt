// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.feature.capture

import java.nio.ByteBuffer
import kotlin.random.Random
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.measureTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FrameAnalysisTest {
    /** Whatever lies between the end of a row and the start of the next is white noise that must not count. */
    private fun frame(width: Int, height: Int, rowStride: Int = width, luma: (x: Int, y: Int) -> Int): LumaFrame {
        val noise = Random(1)
        // Like a camera, which leaves out the padding after the last row.
        val pixels = ByteArray(rowStride * (height - 1) + width) { at ->
            val x = at % rowStride
            (if (x < width) luma(x, at / rowStride) else noise.nextInt(256)).toByte()
        }
        return LumaFrame(width, height, rowStride, ByteBuffer.wrap(pixels))
    }

    /** Starts with old marks, because the array is used again for every frame. */
    private fun marks(frame: LumaFrame, mark: (LumaFrame, ByteArray) -> Unit): List<Pair<Int, Int>> {
        val into = ByteArray(frame.width * frame.height) { 1 }
        mark(frame, into)
        assertTrue(into.all { it in 0..1 })
        return into.indices.filter { into[it] == 1.toByte() }.map { it % frame.width to it / frame.width }
    }

    @Test
    fun `flat grey fills one bin and marks nothing`() {
        val grey = frame(32, 24) { _, _ -> 130 }
        val bins = histogram(grey)
        assertEquals(64, bins.size)
        assertEquals(32 * 24, bins[130 / 4])
        assertEquals(32 * 24, bins.sum())
        assertTrue(marks(grey, ::edges).isEmpty())
        assertTrue(marks(grey, ::bright).isEmpty())
    }

    @Test
    fun `black and white use the outer bins`() {
        val bins = histogram(frame(10, 10) { x, _ -> if (x < 3) 0 else 255 })
        assertEquals(30, bins.first())
        assertEquals(70, bins.last())
    }

    @Test
    fun `a sharp border marks only the pixels next to it`() {
        val inside = 1 until 23
        val upright = marks(frame(32, 24) { x, _ -> if (x < 16) 0 else 255 }, ::edges)
        assertEquals(inside.flatMap { y -> listOf(15 to y, 16 to y) }.toSet(), upright.toSet())

        val level = marks(frame(32, 24) { _, y -> if (y < 12) 255 else 0 }, ::edges)
        assertEquals((1 until 31).flatMap { x -> listOf(x to 11, x to 12) }.toSet(), level.toSet())
    }

    @Test
    fun `a soft ramp marks nothing`() {
        assertTrue(marks(frame(64, 48) { x, y -> x * 2 + y * 2 }, ::edges).isEmpty())
    }

    @Test
    fun `bright starts at 250`() {
        val levels = listOf(249, 250, 255, 0)
        assertEquals(listOf(1 to 0, 2 to 0), marks(frame(4, 1) { x, _ -> levels[x] }, ::bright))
    }

    @Test
    fun `padding after each row is skipped`() {
        val picture = { x: Int, y: Int -> if (x < 16) 40 else 200 + y }
        val tight = frame(32, 24, luma = picture)
        val padded = frame(32, 24, rowStride = 48, luma = picture)
        assertEquals(histogram(tight).toList(), histogram(padded).toList())
        assertEquals(marks(tight, ::edges), marks(padded, ::edges))
        assertEquals(marks(tight, ::bright), marks(padded, ::bright))
        assertTrue(marks(padded, ::edges).isNotEmpty())
    }

    @Test
    fun `a full frame is fast enough`() {
        val noise = Random(2)
        val busy = frame(640, 480, rowStride = 704) { _, _ -> noise.nextInt(256) }
        val into = ByteArray(640 * 480)
        val times = List(60) {
            measureTime {
                histogram(busy)
                edges(busy, into)
                bright(busy, into)
            }
        }
        // The best of the later runs, so that a busy computer does not matter.
        val best = times.drop(30).min()
        assertTrue("$best", best < 15.milliseconds)
    }
}
