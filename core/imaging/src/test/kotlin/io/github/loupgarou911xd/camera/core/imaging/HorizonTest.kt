// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.core.imaging

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.tan
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HorizonTest {
    private val cylinder = Cylinder(500f, 400, 0f)

    @Test
    fun `gravity decides, not how the photos were drawn`() {
        val horizon = Horizon()
        for (yaw in -60..60 step 20) {
            val said = Attitude.of(yaw.toFloat(), 3f, 90f)
            horizon.add(said, said)
        }
        assertArrayEquals(doubleArrayOf(0.0, 1.0, 0.0), horizon.up(), 1e-5)
        // Everything was drawn 2 degrees too high, so up is behind the one who looks ahead.
        val leaning = Horizon()
        leaning.add(Attitude.of(0f, 2f, 0f), Attitude.of(0f, 0f, 0f))
        assertArrayEquals(doubleArrayOf(0.0, 0.99939, -0.0349), leaning.up(), 1e-4)
    }

    @Test
    fun `a leaning line becomes level`() {
        val horizon = Horizon().apply { add(Attitude.of(0f, 2f, 0f), Attitude.of(0f, 0f, 0f)) }
        val width = 1400
        // The line is where the horizon was drawn: 2 degrees up ahead, and level at the sides.
        fun line(x: Int) = 199.5 - 500 * tan(Math.toRadians(2.0)) * cos((x - 700) / 500.0)
        val luma = ByteArray(width * 400) { if (abs(it / width - line(it % width)) < 3) 200.toByte() else 50 }
        val colour = ByteArray(width / 2 * 200) { -128 }
        val spans = Spans(IntArray(width) { 0 }, IntArray(width) { 400 })
        val canvas = Canvas(-700, width, 400, luma, colour, colour, spans)
        assertNull(Levelling.of(canvas, cylinder, doubleArrayOf(0.0, 1.0, 0.0)))
        val levelling = checkNotNull(Levelling.of(canvas, cylinder, horizon.up()))
        val area = checkNotNull(runBlocking { levelling.spans() }.largestArea())
        assertTrue("${area.width} by ${area.height}", area.width > 1300 && area.height > 340)
        val rows = List(area.height) { y -> IntArray(area.width).also { levelling.draw(area.top + y, area.left, area.width, it) } }
        for (x in 0 until area.width step 20) {
            val levels = rows.map { ((it[x] and 0xFF) - 50).toDouble() }
            val middle = levels.withIndex().sumOf { (y, level) -> y * level } / levels.sum()
            assertEquals("Column $x", 199.5, area.top + middle, 0.6)
        }
    }
}
