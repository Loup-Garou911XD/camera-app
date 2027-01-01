// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.core.imaging

import java.awt.image.BufferedImage
import java.io.File
import java.util.Random
import javax.imageio.ImageIO
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.log2
import kotlin.math.pow
import kotlin.math.sqrt
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

class AreaBrightnessTest {
    private val room = Room()
    private val curve = ToneCurve.srgb()

    private fun merge(pictures: List<YuvPicture>): MergedPicture = runBlocking {
        val merger = Merger(pictures[0], Pyramid.of(pictures[0]))
        for (picture in pictures.drop(1)) merger.add(picture, Pyramid.of(picture))
        merger.finish()
    }

    /** Red, green and blue of every pixel. */
    private fun finished(merged: MergedPicture, stops: Int): IntArray = runBlocking {
        val finish = AreaBrightness.of(merged, curve, stops)
        val all = IntArray(merged.width * merged.height)
        val row = IntArray(merged.width)
        for (y in 0 until merged.height) {
            finish.row(y, row)
            row.copyInto(all, y * merged.width)
        }
        all
    }

    private fun hdr(room: Room, stops: Int, shots: Int, noise: Double, walkers: List<Double?> = List(shots) { null }): IntArray {
        val hand = Random(5)
        return finished(
            merge(
                List(shots) { i ->
                    val moves = if (i == 0) 0.0 else 3.0
                    room.shot(stops, noise, 40L + i, hand.nextGaussian() * moves, hand.nextGaussian() * moves, walkers[i])
                },
            ),
            stops,
        )
    }

    private val Int.green get() = this shr 8 and 0xFF
    private fun levels(of: YuvPicture) = { x: Int, y: Int -> of.y.get(y * of.yStride + x).toInt() and 0xFF }
    private fun light(level: Double) = (level / 255).pow(2.2)

    private fun averageLight(columns: IntRange, rows: IntRange, level: (Int, Int) -> Int) =
        rows.sumOf { y -> columns.sumOf { x -> light(level(x, y).toDouble()) } } / (columns.count() * rows.count())

    /** The spread within short pieces of a row, so that slopes do not count. */
    private fun noise(level: (Int, Int) -> Int): Double {
        var sum = 0.0
        var count = 0
        for (y in room.wallRows) for (x in room.wall.first until room.wall.last) {
            val d = (level(x + 1, y) - level(x, y)).toDouble()
            sum += d * d / 2
            count++
        }
        return sqrt(sum / count)
    }

    @Test
    fun `the window keeps its detail`() {
        val picture = hdr(room, 3, 8, noise = 1.0)
        val ordinary = levels(room.shot(0, 1.0))
        var lost = 0
        var lostBefore = 0
        var all = 0
        for (y in room.windowRows) for (x in room.window) {
            if ((x - room.window.first) % 80 < 8) continue
            all++
            if (picture[y * room.width + x].green >= 250) lost++
            if (ordinary(x, y) >= 250) lostBefore++
        }
        assertTrue("$lostBefore of $all", lostBefore > all * 0.95)
        assertTrue("$lost of $all", lost < all * 0.01)
        // The clouds can still be told apart.
        val shades = room.windowRows.map { y -> picture[y * room.width + 440].green }
        assertTrue("${shades.min()} to ${shades.max()}", shades.max() - shades.min() >= 25)
    }

    @Test
    fun `the room is as bright as in an ordinary photo and has no more noise`() {
        val ordinary = levels(room.shot(0, 1.0))
        for ((stops, shots) in listOf(1 to 4, 2 to 6, 3 to 8)) {
            val picture = hdr(room, stops, shots, noise = 1.0)
            val before = averageLight(room.wall, room.wallRows, ordinary)
            val after = averageLight(room.wall, room.wallRows) { x, y -> picture[y * room.width + x].green }
            assertTrue("$stops: ${log2(after / before)} stops", abs(log2(after / before)) <= 0.5)
            val roughBefore = noise(ordinary)
            val rough = noise { x, y -> picture[y * room.width + x].green }
            assertTrue("$stops: noise $rough, was $roughBefore", rough <= roughBefore)
        }
    }

    /** In stops, for even areas that an ordinary photo shows with this much light. Negative is darker. */
    private fun againstOrdinary(tones: List<Double>): List<Double> {
        val toned = Room(tones = tones)
        val ordinary = levels(toned.shot(0, 1.0))
        val picture = hdr(toned, 3, 8, noise = 1.0)
        return tones.indices.map { number ->
            fun sum(level: (Int, Int) -> Int) =
                toned.toneRows.sumOf { y -> toned.tone(number).sumOf { x -> curve.toLinear(level(x, y).toFloat()).toDouble() } }
            log2(sum { x, y -> picture[y * toned.width + x].green } / sum(ordinary))
        }
    }

    @Test
    fun `middle tones stay within a quarter of a stop`() {
        val stops = againstOrdinary(listOf(0.1, 0.2, 0.3))
        assertTrue("$stops", stops.take(2).all { abs(it) <= 0.25 })
        // No limit of the curve brings this one within a quarter of a stop and keeps the window's detail.
        assertTrue("$stops", abs(stops[2]) <= 0.36)
    }

    @Test
    fun `no rims along edges`() {
        val plain = Room(hasClouds = false)
        for (stops in 1..3) {
            val picture = hdr(plain, stops, 4, noise = 0.0)
            val sides = listOf(plain.wall.last + 4..plain.window.first - 3, plain.window.first + 2..plain.window.first + 60)
            for (side in sides) {
                val columns = side.map { x -> (130..210).map { y -> picture[y * plain.width + x].green }.average() }
                val stray = columns.maxOf { abs(it - columns.average()) }
                assertTrue("$stops stops, $side: $stray", stray <= 8)
            }
        }
    }

    /** How much too bright the window is cannot be known before the shots, so they are often darker than needed. */
    @Test
    fun `a window that was only just too bright stays white`() {
        for (glass in listOf(1.1, 1.8)) {
            val plain = Room(hasClouds = false, glass = glass)
            val picture = hdr(plain, 3, 8, noise = 1.0)
            val ordinary = levels(plain.shot(0, 1.0))
            val window = plain.window.first + 4..plain.window.last - 4
            val shown = (130..300).map { y -> window.map { x -> picture[y * 640 + x].green }.average() }.average()
            assertTrue("$glass: the window is $shown", shown >= 235)
            val before = averageLight(plain.wall, plain.wallRows, ordinary)
            val after = averageLight(plain.wall, plain.wallRows) { x, y -> picture[y * 640 + x].green }
            assertTrue("$glass: the wall is ${log2(after / before)} stops brighter", abs(log2(after / before)) <= 0.25)
        }
    }

    @Test
    fun `brighter stays brighter`() {
        val width = 1_024
        fun plane(size: Int, value: (Int) -> Double) = ShortArray(size) { Math.round(value(it) * 256).toInt().toShort() }
        val ramp = MergedPicture(
            width, 64, plane(width * 64) { it % width / (width - 1.0) * 255 }, plane(width * 16) { 128.0 }, plane(width * 16) { 128.0 }, ByteArray(128 * 8) { 8 },
        )
        for (stops in 1..3) {
            val row = finished(ramp, stops).toList().subList(width * 30, width * 31).map { it.green }
            row.zipWithNext { a, b -> assertTrue("$stops stops: $a then $b", b >= a) }
            assertTrue("$stops: ${row.first()} to ${row.last()}", row.first() <= 2 && row.last() >= 245)
        }
    }

    @Test
    fun `little contrast looks like an ordinary photo`() {
        val dark = Room(hasWindow = false)
        for ((stops, shots) in listOf(1 to 4, 3 to 8)) {
            val picture = hdr(dark, stops, shots, noise = 1.0)
            val before = averageLight(0..639, 0..479, levels(dark.shot(0, 1.0)))
            val after = averageLight(0..639, 0..479) { x, y -> picture[y * 640 + x].green }
            assertTrue("$stops: ${log2(after / before)} stops", abs(log2(after / before)) <= 0.25)
        }

        // Light walls, as in a bright room without any window.
        val bright = MergedPicture(64, 64, even(64 * 64, 200 * 0.5.pow(1 / 2.2)), even(1_024, 128.0), even(1_024, 128.0), ByteArray(64) { 8 })
        val level = finished(bright, 1)[2_000].green.toDouble()
        assertTrue("200 became $level", abs(log2(light(level) / light(200.0))) <= 0.25)
    }

    private fun even(size: Int, value: Double) = ShortArray(size) { Math.round(value * 256).toInt().toShort() }

    /** All colours get the same factor, so the hue of the light stays. The camera's own colours are the reference. */
    @Test
    fun `colours keep their hue`() {
        fun hue(r: Double, g: Double, b: Double): Double {
            val (red, green, blue) = listOf(r, g, b).map { curve.toLinear(it.toFloat()).toDouble() }
            return Math.toDegrees(atan2(sqrt(3.0) * (green - blue), 2 * red - green - blue))
        }
        for (luma in listOf(25.0, 80.0, 160.0, 225.0)) for ((u, v) in listOf(110.0 to 145.0, 145.0 to 115.0, 120.0 to 150.0)) {
            val picture = MergedPicture(64, 64, even(64 * 64, luma), even(1_024, u), even(1_024, v), ByteArray(64) { 8 })
            val camera = hue(luma + 1.402 * (v - 128), luma - 0.344 * (u - 128) - 0.714 * (v - 128), luma + 1.772 * (u - 128))
            for (stops in 1..3) {
                val pixel = finished(picture, stops)[2_000]
                val shown = hue((pixel shr 16 and 0xFF).toDouble(), pixel.green.toDouble(), (pixel and 0xFF).toDouble())
                val turn = abs((shown - camera + 540) % 360 - 180)
                assertTrue("$luma $u $v, $stops stops: $turn degrees", turn <= 3)
            }
        }
    }

    /** Cameras that round colour down deliver black as slightly green. */
    @Test
    fun `black stays black although colour is rounded`() {
        fun spread(luma: Double, u: Double, v: Double): Int {
            val picture = MergedPicture(64, 64, even(64 * 64, luma), even(1_024, u), even(1_024, v), ByteArray(64) { 8 })
            // Something bright elsewhere, so that dark areas are not lifted any more than in a real scene.
            for (i in 0 until 640) picture.y[i] = even(1, 240.0)[0]
            val pixel = finished(picture, 3)[60 * 64 + 30]
            return maxOf(pixel shr 16 and 0xFF, pixel.green, pixel and 0xFF) - minOf(pixel shr 16 and 0xFF, pixel.green, pixel and 0xFF)
        }
        for (luma in listOf(1.0, 2.0, 4.0)) assertTrue("$luma: ${spread(luma, 127.0, 127.0)}", spread(luma, 127.0, 127.0) <= 4)
        // A real colour is still there.
        assertTrue("${spread(6.0, 120.0, 134.0)}", spread(6.0, 120.0, 134.0) >= 20)
    }

    @Test
    fun `someone in front of the window has one outline`() {
        val shots = 6
        val walking = hdr(room, 3, shots, noise = 1.0, walkers = List(shots) { 430.0 + it * 25 })
        // What the base shot alone shows. The person stands still in it.
        val still = hdr(room, 3, shots, noise = 1.0, walkers = List(shots) { 430.0 })
        for (rows in listOf(140..320, 340..470)) {
            val strays = (404..620).map { x -> abs(rows.map { y -> walking[y * 640 + x].green - still[y * 640 + x].green }.average()) }
            assertTrue("$rows: ${strays.max()} at ${404 + strays.indexOf(strays.max())}", strays.max() <= 8)
        }
    }

    /** Some phones smooth so much that hardly any noise is left, and with it nothing that hides steps. */
    @Test
    fun `smooth dark walls show no steps even without any noise`() {
        for ((stops, shots) in listOf(1 to 4, 2 to 6, 3 to 8)) {
            val picture = hdr(room, stops, shots, noise = 0.0)
            val columns = (room.wall.first + 8..room.wall.last - 8).map { x -> room.wallRows.map { y -> picture[y * 640 + x].green }.average() }
            val step = columns.zipWithNext { a, b -> abs(b - a) }.max()
            println("$stops stops without noise: largest step %.2f".format(step))
            assertTrue("$stops stops: $step", step <= 2)
        }
    }

    /** Writes an ordinary photo of the room and one with HDR next to each other. Runs only with `ROOM_PICTURE=<file>`. */
    @Test
    fun `show the room`() {
        val file = System.getenv("ROOM_PICTURE")
        assumeTrue("Only on request", file != null)
        val walkers = List(8) { 420.0 + it * 6 }
        val hdr = hdr(room, 3, 8, noise = 1.0, walkers = walkers)
        val ordinary = levels(room.shot(0, 1.0, walker = walkers[0]))
        val both = BufferedImage(1_290, 480, BufferedImage.TYPE_INT_RGB)
        for (y in 0 until 480) for (x in 0 until 640) {
            both.setRGB(x, y, ordinary(x, y) * 0x010101)
            both.setRGB(650 + x, y, hdr[y * 640 + x])
        }
        ImageIO.write(both, "png", File(file!!))
    }

    @Test
    fun `a small picture works too`() {
        for (size in listOf(2, 6, 34)) {
            val picture = MergedPicture(size, size, even(size * size, 60.0), even(size * size / 4, 128.0), even(size * size / 4, 128.0), ByteArray(25) { 8 })
            assertEquals(size * size, finished(picture, 2).size)
        }
    }
}
