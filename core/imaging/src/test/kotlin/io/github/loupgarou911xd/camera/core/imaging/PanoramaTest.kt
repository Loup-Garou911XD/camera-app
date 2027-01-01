// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.core.imaging

import java.awt.image.BufferedImage
import java.io.File
import java.util.Random
import javax.imageio.ImageIO
import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.roundToInt
import kotlin.math.tan
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Turns of 12 shots that together cover 175 degrees, unless a test needs something else. */
class PanoramaTest {
    private val turns = Turns()
    private val focal = turns.focalPixels.toFloat()

    @Test
    fun `the horizon stays level`() = turns.everyWay { name, yaws, roll ->
        val seen = Seen(turns, turns.join(yaws, roll, noise = 0.2), yaws[0].toDouble())
        val rows = seen.line(0.0)
        assertTrue("$name covers ${seen.picture.width}", seen.yaw(seen.picture.width - 1) - seen.yaw(0) > 160)
        assertTrue("$name: from ${rows.min()} to ${rows.max()}", rows.max() - rows.min() <= Math.toRadians(0.5) * focal)
    }

    @Test
    fun `an even sky has no steps`() {
        // Noise of 2 levels at the brightness of the sky.
        val noise = 2 / Scenes.deviation(Turns.SKY)
        for (roll in listOf(0f, 90f)) for (direction in listOf(1, -1)) {
            val step = turns.stepFor(roll) * direction
            val yaws = yaws(90 - step * (SHOTS - 1) / 2, step)
            val seen = Seen(turns, turns.join(yaws, roll, noise = noise, darkCorners = 0.2), yaws[0].toDouble())
            val columns = seen.column(Turns.PLAIN.start + 1).roundToInt()..seen.column(Turns.PLAIN.endInclusive - 1).roundToInt()
            for (from in listOf(2.0, 8.0)) {
                val rows = seen.row(from + 6).roundToInt()..seen.row(from).roundToInt()
                val levels = columns.map { x -> rows.map { seen.at(x, it) }.average() }
                assertTrue("The sky is not there", levels.min() > 130)
                for (apart in 1..NEAR_BY) {
                    val most = (0 until levels.size - apart).maxOf { abs(levels[it] - levels[it + apart]) }
                    assertTrue("Roll $roll, direction $direction: a step of $most", most <= 2)
                }
            }
        }
    }

    @Test
    fun `a plain wall does not make it jump`() {
        for (roll in listOf(0f, 90f)) for (direction in listOf(1, -1)) {
            val step = turns.stepFor(roll) * direction
            val yaws = yaws(90 - step * (SHOTS - 1) / 2, step)
            val seen = Seen(turns, turns.join(yaws, roll, noise = 0.15), yaws[0].toDouble())
            val found = turns.posts.associateWith { seen.post(it) }
                .filterValues { it.isNotEmpty() }.map { (post, columns) -> post to columns.average() }
            val before = found.filter { it.first < Turns.PLAIN.start }
            val after = found.filter { it.first > Turns.PLAIN.endInclusive }
            assertTrue(before.isNotEmpty() && after.isNotEmpty())
            for ((a, atA) in before) for ((b, atB) in after) {
                val off = atB - atA - (seen.column(b) - seen.column(a))
                assertTrue("Roll $roll, direction $direction: $a to $b off by $off", abs(off) <= 3)
            }
        }
    }

    @Test
    fun `someone walking against the turn is whole or missing`() {
        for (direction in listOf(1, -1)) for (roll in listOf(0f, 90f)) {
            val speed = if ((direction > 0) == (roll == 0f)) -6.0 else -3.5
            val name = "Direction $direction, speed $speed, roll $roll"
            val step = turns.stepFor(roll) * direction
            val yaws = yaws(-60f * direction, step)
            fun walker(shot: Int) = direction * shot * speed
            val seen = Seen(turns, turns.join(yaws, roll, noise = 0.15, walker = ::walker), yaws[0].toDouble())
            val shots = yaws.indices.filter { abs(walker(it) - yaws[it]) < 34 }
            val around = (Turns.WALKER / 2 + 2) / 180 * Math.PI * seen.cylinder.pixelsPerRadian
            val drawn = shots.associateWith { k ->
                val middle = seen.column(walker(k))
                seen.drawn(walker(k), (middle - around).roundToInt()..(middle + around).roundToInt())
            }
            val empty = seen.drawn()
            // Every square shows either the background or the walker as one of the shots saw him.
            val whole = IntArray(SHOTS)
            val none = IntArray(SHOTS)
            var strange = 0
            var squares = 0
            for (y in 0..seen.picture.height - Seen.SQUARE step Seen.SQUARE) for (x in 0..seen.picture.width - Seen.SQUARE step Seen.SQUARE) {
                squares++
                val background = seen.difference(x, y, empty)
                fun away(k: Int) = abs(seen.yaw(x + Seen.SQUARE / 2) - walker(k))
                val fits = shots.filter { away(it) < Turns.WALKER / 2 + 0.8 }.associateWith { seen.difference(x, y, drawn.getValue(it)) }
                if (minOf(background, fits.values.minOrNull() ?: background) > 8) strange++
                for ((k, own) in fits) {
                    if (away(k) > Turns.WALKER / 2 - 0.8 || seen.pitch(y) > Turns.WALKER_TOP - 0.8) continue
                    val other = minOf(background, fits.filterKeys { it != k }.values.minOrNull() ?: background)
                    // Where he looks like what else could be there, nothing can be said.
                    if (abs(own - other) < 6) continue
                    if (own < other) whole[k]++ else none[k]++
                }
            }
            assertTrue("$name: $strange of $squares show neither", strange <= squares * 0.002)
            for (k in shots) {
                val all = whole[k] + none[k]
                assertTrue("$name: shot $k cut, ${whole[k]} of $all", minOf(whole[k], none[k]) <= all * 0.03)
            }
        }
    }

    @Test
    fun `a close object breaks by a few pixels at most`() {
        // An object moves by a fifteenth of the turn, here by 4 pixels between two shots.
        val step = Math.toDegrees(4 / turns.focalPixels).toFloat() * 15
        for (direction in listOf(1, -1)) for (roll in listOf(0f, 90f)) {
            val near = if ((direction > 0) == (roll == 0f)) 0.0 else 9.0
            val yaws = yaws(-step * direction * (SHOTS - 1) / 2, step * direction)
            val seen = Seen(turns, turns.join(yaws, roll, near = near), yaws[0].toDouble())
            fun degrees(pixels: Double) = Math.toDegrees(pixels / seen.cylinder.pixelsPerRadian)
            val shifts = (-32..32).map { it * 0.5 }
            val rows = seen.row(Turns.NEAR_TOP - 1.5).roundToInt() until seen.picture.height - 12 step 4
            val middle = seen.column(near).roundToInt()
            // Everything may be a little aside there. The object is searched on the background as it is.
            val aside = shifts.minBy { shift ->
                rows.sumOf { y ->
                    (middle - 70..middle + 70).filter { abs(it - middle) > 50 }.sumOf { x ->
                        abs(seen.at(x, y) - turns.trueLuma(seen.yaw(x) - degrees(shift), seen.pitch(y)))
                    }
                }
            }
            for (side in listOf(-1, 1)) {
                val edge = seen.column(near + side * Turns.NEAR / 2).roundToInt()
                // Where the edge is, judged by what the drawing would show around it.
                val found = rows.map { y ->
                    shifts.minBy { shift ->
                        (edge - 26..edge + 26).sumOf { x ->
                            (0 until 12 step 2).sumOf { dy ->
                                val yaw = seen.yaw(x) - degrees(aside)
                                abs(seen.at(x, y + dy) - turns.luma(yaw, seen.pitch(y + dy), null, near + degrees(shift - aside)))
                            }
                        }
                    }
                }
                val jump = found.zipWithNext { a, b -> abs(a - b) }.max()
                assertTrue("Direction $direction, roll $roll, side $side: a jump of $jump in $found", jump <= 2)
            }
        }
    }

    @Test
    fun `drifting up costs only that height`() = turns.everyWay { name, yaws, roll ->
        val level = Seen(turns, turns.join(yaws, roll), yaws[0].toDouble()).heightInDegrees
        for (drift in listOf(5f, -5f)) {
            val seen = Seen(turns, turns.join(yaws, roll, pitch = { it * drift / (SHOTS - 1) }), yaws[0].toDouble())
            assertTrue("$name: ${seen.heightInDegrees} of $level degrees", seen.heightInDegrees >= level - 6)
            assertNoEmptyBorder("$name, drift $drift", seen)
        }
    }

    /** All along the border the picture shows what is there. */
    private fun assertNoEmptyBorder(name: String, seen: Seen) {
        val picture = seen.picture
        val drawn = seen.drawn()
        for (y in 0..picture.height - Seen.SQUARE step Seen.SQUARE) for (x in 0..picture.width - Seen.SQUARE step Seen.SQUARE) {
            val isInside = y >= Seen.SQUARE && y < picture.height - 2 * Seen.SQUARE && x >= Seen.SQUARE && x < picture.width - 2 * Seen.SQUARE
            if (isInside) continue
            val off = seen.difference(x, y, drawn)
            assertTrue("$name: ($x, $y) of ${picture.width} by ${picture.height} is off by $off", off < 12)
        }
        assertTrue("$name: black", seen.luma.min() > 1)
    }

    @Test
    fun `a photo too far away is refused`() {
        for (direction in listOf(1, -1)) for (roll in listOf(0f, 90f)) {
            val view = 2 * Math.toDegrees(atan((if (roll == 0f) turns.width else turns.height) / 2 / turns.focalPixels)).toFloat()
            val yaws = yaws(0f, 11f * direction, 4)
            val panorama = turns.join(yaws, roll)
            fun add(shared: Float): Boolean {
                val attitude = Attitude.of(yaws.last() + direction * view * (1 - shared), 0f, roll)
                return runBlocking { panorama.add(turns.shot(attitude), attitude) }
            }
            val strip = panorama.strip(60)
            val degrees = panorama.degrees
            val before = Seen(turns, panorama, 0.0)
            assertFalse(add(0.2f))
            assertFalse(add(-0.5f))
            assertEquals(4, panorama.shots)
            assertEquals(degrees, panorama.degrees, 0f)
            assertArrayEquals(strip.argb, panorama.strip(60).argb)
            assertArrayEquals(before.luma, Seen(turns, panorama, 0.0).luma, 0f)
            assertTrue(add(0.3f))
            assertEquals(degrees + view * 0.7f, panorama.degrees, 1f)
        }
    }

    @Test
    fun `one photo alone`() {
        for (roll in listOf(0f, 90f, 4f)) {
            val panorama = turns.join(listOf(30f), roll)
            val seen = Seen(turns, panorama, 30.0)
            // An upright rectangle in a photo that is held at a slant is smaller.
            val least = turns.width * turns.height * if (roll == 4f) 0.65 else 0.75
            val size = "${seen.picture.width} by ${seen.picture.height}"
            assertTrue("Roll $roll: $size", seen.picture.width * seen.picture.height > least)
            assertNoEmptyBorder("Roll $roll", seen)
        }
    }

    @Test
    fun `a second photo that does not fit leaves the first alone`() {
        val panorama = turns.join(listOf(0f))
        val before = Seen(turns, panorama, 0.0).luma
        val far = Attitude.of(50f, 0f, 0f)
        assertFalse(runBlocking { panorama.add(turns.shot(far), far) })
        assertArrayEquals(before, Seen(turns, panorama, 0.0).luma, 0f)
        val near = Attitude.of(-15f, 0f, 0f)
        assertTrue(runBlocking { panorama.add(turns.shot(near), near) })
        assertEquals(2, panorama.shots)
    }

    @Test
    fun `too little memory for a photo costs only that photo`() {
        // The motion data lean another way each time, so that gravity must not count twice either.
        val shots = List(3) { Attitude.of(it * 15f, 0f, it - 1f) to turns.shot(Attitude.of(it * 15f, 0f, 0f)) }
        val panorama = Panorama(focal, turns.width, turns.height)
        val untouched = Panorama(focal, turns.width, turns.height)
        for ((count, shot) in shots.withIndex()) {
            val (attitude, picture) = shot
            var fails = 0
            while (true) {
                var step = 0
                panorama.beforeStep = { if (step++ == fails) throw OutOfMemoryError() }
                try {
                    assertTrue(runBlocking { panorama.add(picture, attitude) })
                    break
                } catch (_: OutOfMemoryError) {
                    fails++
                }
                val name = "Shot $count, step $fails"
                assertEquals(name, count, panorama.shots)
                assertEquals(name, untouched.found.map { it.matrix.toList() }, panorama.found.map { it.matrix.toList() })
                if (count > 0) assertArrayEquals(name, untouched.strip(turns.height).argb, panorama.strip(turns.height).argb)
                if (count > 0) assertArrayEquals(name, Seen(turns, untouched, 0.0).luma, Seen(turns, panorama, 0.0).luma, 0f)
            }
            assertTrue("$fails steps", fails >= 3)
            assertTrue(runBlocking { untouched.add(picture, attitude) })
        }
        assertArrayEquals(Seen(turns, untouched, 0.0).luma, Seen(turns, panorama, 0.0).luma, 0f)
    }

    @Test
    fun `steep photos and photos that add nothing are refused`() {
        val panorama = Panorama(focal, turns.width, turns.height)
        fun add(yaw: Float, pitch: Float) = Attitude.of(yaw, pitch, 0f).let { runBlocking { panorama.add(turns.shot(it), it) } }
        assertFalse(add(0f, 50f))
        assertEquals(0, panorama.shots)
        assertTrue(add(0f, 0f))
        assertFalse(add(10f, -50f))
        assertTrue(add(15f, 0f))
        assertFalse(add(5f, 0f))
        assertEquals(2, panorama.shots)
    }

    @Test
    fun `it ends at 180 degrees and does not care where it starts`() {
        for (direction in listOf(1, -1)) {
            val panorama = Panorama(focal, turns.width, turns.height, mostPixels = 600_000)
            var taken = 0
            for (i in 0 until 9) {
                val attitude = Attitude.of(turnBetween(0f, 150f * direction + i * 20f * direction), 0f, 0f)
                if (!runBlocking { panorama.add(turns.shot(attitude), attitude) }) break
                taken++
            }
            // Six steps of 20 degrees besides the view of 60. The next photo has nothing to add.
            assertEquals(7, taken)
            assertEquals(180f, panorama.degrees, 1f)
            val seen = Seen(turns, panorama, 150.0 * direction)
            assertTrue("${seen.picture.width} by ${seen.picture.height}", seen.picture.width * seen.picture.height <= 600_000)
            seen.checkLines("Direction $direction around the back", most = 1.0, leastLines = 1)
        }
    }

    @Test
    fun `the strip shows what is there so far`() {
        val panorama = turns.join(yaws(-40f, 12f, 3))
        val strip = panorama.strip(48)
        assertEquals(48, strip.height)
        assertEquals(strip.width * strip.height, strip.argb.size)
        assertEquals(84 / 180.0 * Math.PI * focal / panorama.cylinder.height * 48, strip.width.toDouble(), 2.0)
        // The level line crosses it from side to side.
        val rows = (4 until strip.width - 4).map { x -> (8 until 40).maxBy { strip.argb[it * strip.width + x] shr 8 and 0xFF } }
        assertTrue("$rows", rows.count { abs(it - 23.5) <= 1 } > rows.size * 0.9)
    }

    /** Draws panoramas to look at, next to the file named by the environment variable `TURN_PICTURE`. */
    @Test
    fun drawToLookAt() {
        val file = System.getenv("TURN_PICTURE")?.let(::File)
        assumeTrue("Only on request", file != null)
        fun save(name: String, panorama: Panorama) {
            val picture = runBlocking { panorama.finish() }
            val image = BufferedImage(picture.width, picture.height, BufferedImage.TYPE_INT_RGB)
            val row = IntArray(picture.width)
            for (y in 0 until picture.height) {
                picture.row(y, row)
                image.setRGB(0, y, picture.width, 1, row, 0, picture.width)
            }
            ImageIO.write(image, "png", File(file!!.absoluteFile.parentFile, "${file.nameWithoutExtension}-$name.png"))
        }
        val random = Random(5)
        fun off() = random.nextFloat() * 4 - 2
        fun wrong(attitude: Attitude) = Attitude.of(attitude.yaw + off(), attitude.pitch + off(), attitude.roll + off())
        save("right", turns.join(yaws(-60f, turns.stepFor(90f)), 90f, noise = 0.15, darkCorners = 0.2))
        save("left", turns.join(yaws(60f, -turns.stepFor(0f)), 0f, focal * 1.03f, 0.15, 0.2, wrong = ::wrong))
        save("walker", turns.join(yaws(-60f, turns.stepFor(0f)), noise = 0.15, darkCorners = 0.2, walker = { it * -6.0 }, near = 25.0))
    }

    private companion object {
        /** A step in the sky is what changes within this many columns. */
        const val NEAR_BY = 8
    }
}
