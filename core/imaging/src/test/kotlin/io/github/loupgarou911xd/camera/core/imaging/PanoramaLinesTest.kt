// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.core.imaging

import java.util.Random
import kotlin.math.abs
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Turns past level lines at several heights, like shelves or blinds. Moved by the distance of two lines, two photos
 * fit nearly as well as at their true place.
 */
class PanoramaLinesTest {
    private val single = Turns()
    private val even = Turns(lines = listOf(-20.0, -10.0, 0.0, 10.0, 20.0))
    private val uneven = Turns(lines = listOf(-17.0, -6.0, 0.0, 11.0, 19.0))
    private val close = Turns(lines = (-4..4).map { it * 6.5 })

    private val drawn = mutableMapOf<Pair<Turns, Float>, List<YuvPicture>>()

    /** Motion data of which every angle of every photo is wrong by up to [most] degrees. */
    private fun wrong(most: Float, seed: Int): (Attitude) -> Attitude {
        val random = Random(1000L + seed)
        fun off() = (random.nextFloat() * 2 - 1) * most
        return { Attitude.of(it.yaw + off(), it.pitch + off(), it.roll + off()) }
    }

    /** With noise and dark corners. A turn to the left has the same shots as one to the right, so each is drawn once. */
    private fun shots(turns: Turns, yaws: List<Float>, roll: Float): List<YuvPicture> {
        val sorted = yaws.sorted()
        val shots = drawn.getOrPut(turns to roll) {
            inParallel(sorted.size) { turns.shot(Attitude.of(sorted[it], 0f, roll), 0.15, 0.2) }
        }
        return if (yaws == sorted) shots else shots.reversed()
    }

    @Test
    fun `lines meet at the seams`() {
        for (turns in listOf(single, even, uneven)) turns.everyWay { name, yaws, roll ->
            Seen(turns, turns.join(yaws, roll), yaws[0].toDouble()).checkLines(name, most = 1.0)
        }
    }

    @Test
    fun `lines meet with a wrong lens and wrong motion data`() {
        var seed = 0
        for (most in listOf(1f, 2f)) for (turns in listOf(single, even, uneven, close)) turns.everyWay { way, yaws, roll ->
            seed++
            val lens = if (seed % 3 == 0) 1.03f else 0.97f
            val name = "$way, lines ${turns.lines}, series $seed, off by $most, lens $lens"
            val said = yaws.map { Attitude.of(it, 0f, roll) }.map(wrong(most, seed))
            val panorama = turns.join(shots(turns, yaws, roll), said, turns.focalPixels.toFloat() * lens)
            Seen(turns, panorama, yaws[0].toDouble()).checkLines(name, most = 2.0)
            assertEquals(name, 1.0, panorama.focalFound / turns.focalPixels, 0.01)
        }
    }

    @Test
    fun `gravity of all photos makes the horizon level`() {
        for (most in listOf(1f, 2f)) {
            val ranges = mutableListOf<Double>()
            for (seed in 0 until 5) uneven.everyWay { _, yaws, roll ->
                val said = yaws.map { Attitude.of(it, 0f, roll) }.map(wrong(most, 100 + ranges.size))
                val panorama = uneven.join(shots(uneven, yaws, roll), said)
                val seen = Seen(uneven, panorama, yaws[0].toDouble())
                val pitches = seen.line(0.0).map { seen.pitch(it) }
                ranges += pitches.max() - pitches.min()
            }
            ranges.sort()
            val median = ranges[ranges.size / 2]
            assertTrue("Off by $most: $ranges", median <= (if (most == 1f) 0.5 else 1.1))
            assertTrue("Off by $most: $ranges", ranges.last() <= (if (most == 1f) 0.8 else 1.95))
        }
    }

    @Test
    fun `no photo ends up at another line`() {
        var series = 0
        for (most in listOf(1f, 2f)) for (seed in 0 until 3) close.everyWay { way, yaws, roll ->
            series++
            val lens = if (series % 2 == 0) 1.03f else 0.97f
            val said = yaws.map { Attitude.of(it, 0f, roll) }.map(wrong(most, 200 + series))
            val found = close.join(shots(close, yaws, roll), said, close.focalPixels.toFloat() * lens).found
            for (i in 1 until yaws.size) {
                val name = "$way, off by $most, series $series, shot $i"
                assertEquals(name, yaws[1] - yaws[0], found[i].yaw - found[i - 1].yaw, 0.5f)
                assertEquals(name, 0f, turnBetween(found[i - 1].roll, found[i].roll), 1f)
            }
        }
    }

    @Test
    fun `a photo of something else is refused`() {
        for (roll in listOf(0f, 90f)) {
            val panorama = close.join(yaws(-110f, 11f, 3), roll)
            val degrees = panorama.degrees
            val said = Attitude.of(-77f, 0f, roll)
            // Its level lines meet those of the others, but all else is wrong.
            assertFalse(runBlocking { panorama.add(close.shot(Attitude.of(0f, 0f, roll)), said) })
            assertEquals(3, panorama.shots)
            assertEquals(degrees, panorama.degrees, 0f)
            assertTrue(runBlocking { panorama.add(close.shot(said), said) })
        }
    }
}
