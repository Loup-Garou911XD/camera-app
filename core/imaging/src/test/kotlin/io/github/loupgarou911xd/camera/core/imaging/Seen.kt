// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.core.imaging

import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.roundToInt
import kotlin.math.tan
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue

/** Joins shots of drawn surroundings. What the motion data say of each is [wrong]. */
internal fun Turns.join(
    yaws: List<Float>,
    roll: Float = 0f,
    focal: Float = focalPixels.toFloat(),
    noise: Double = 0.0,
    darkCorners: Double = 0.0,
    pitch: (Int) -> Float = { 0f },
    walker: (Int) -> Double? = { null },
    near: Double? = null,
    wrong: (Attitude) -> Attitude = { it },
): Panorama {
    val attitudes = yaws.mapIndexed { i, yaw -> Attitude.of(yaw, pitch(i), roll) }
    val shots = inParallel(yaws.size) { shot(attitudes[it], noise, darkCorners, walker(it), near) }
    return join(shots, attitudes.map(wrong), focal)
}

/** Joins [shots] that are drawn already, of which the motion data [said] this. */
internal fun Turns.join(shots: List<YuvPicture>, said: List<Attitude>, focal: Float = focalPixels.toFloat()): Panorama {
    val panorama = Panorama(focal, width, height)
    for ((i, shot) in shots.withIndex()) {
        assertTrue("Shot $i", runBlocking { panorama.add(shot, said[i]) })
        assertEquals(i + 1, panorama.shots)
    }
    return panorama
}

/** Drawing takes far longer than what is tested. */
internal fun <T> inParallel(count: Int, what: (Int) -> T): List<T> = runBlocking {
    List(count) { async(Dispatchers.Default) { what(it) } }.awaitAll()
}

/** How many shots a turn has unless a test needs something else. */
internal const val SHOTS = 12

/** How far the phone turns between two shots, so that together they cover 175 degrees. */
internal fun Turns.stepFor(roll: Float): Float {
    val view = 2 * Math.toDegrees(atan((if (roll == 0f) width else height) / 2 / focalPixels))
    return (175 - view).toFloat() / (SHOTS - 1)
}

internal fun yaws(from: Float, step: Float, count: Int = SHOTS) = List(count) { from + it * step }

/** Both directions, upright and sideways, over the same places. */
internal fun Turns.everyWay(what: (String, List<Float>, Float) -> Unit) {
    for (roll in listOf(0f, 90f)) {
        val step = stepFor(roll)
        what("Right, roll $roll", yaws(-110f, step), roll)
        what("Left, roll $roll", yaws(-110f + (SHOTS - 1) * step, -step), roll)
    }
}

/** The most that a line moves within 8 pixels. */
internal fun List<Double>.jump() = (0 until size - 8).maxOf { abs(this[it] - this[it + 8]) }

/** A finished panorama of which every place is known, because the yaw is counted from [start]. */
internal class Seen(val turns: Turns, panorama: Panorama, private val start: Double) {
    val picture = runBlocking { panorama.finish() }
    val cylinder = panorama.cylinder
    val luma = FloatArray(picture.width * picture.height)
    private val high = tan(Math.toRadians(cylinder.pitch.toDouble()))

    init {
        val row = IntArray(picture.width)
        for (y in 0 until picture.height) {
            picture.row(y, row)
            for (x in 0 until picture.width) {
                val c = row[x]
                luma[y * picture.width + x] = 0.299f * (c shr 16 and 0xFF) + 0.587f * (c shr 8 and 0xFF) + 0.114f * (c and 0xFF)
            }
        }
    }

    fun yaw(x: Int) = start + Math.toDegrees((picture.left + x) / cylinder.pixelsPerRadian.toDouble())
    fun column(yaw: Double) = Math.toRadians(yaw - start) * cylinder.pixelsPerRadian - picture.left
    fun pitch(y: Int) = pitch(y.toDouble())

    fun pitch(y: Double) =
        Math.toDegrees(atan(high + ((cylinder.height - 1) / 2.0 - picture.top - y) / cylinder.pixelsPerRadian))
    fun row(pitch: Double) =
        (cylinder.height - 1) / 2.0 - picture.top - (tan(Math.toRadians(pitch)) - high) * cylinder.pixelsPerRadian

    fun at(x: Int, y: Int) = luma[y * picture.width + x]
    val heightInDegrees get() = pitch(0) - pitch(picture.height - 1)

    /**
     * The middle of the level line at a [pitch] in each column. It must be there all the way, no more than [aside]
     * degrees from its place.
     */
    fun line(pitch: Double, aside: Double = 2.5): List<Double> {
        val places = row(pitch + aside).roundToInt()..row(pitch - aside).roundToInt()
        return follow("Line at $pitch", 0 until picture.width, picture.height, places) { x, y -> smooth(picture.width, x) { at(it, y) } }
    }

    /** The middle of a post in each row where no level line crosses it. Empty if the post is not in the picture. */
    fun post(yaw: Double, aside: Double = 2.5): List<Double> {
        // Seen from the middle of the picture, or a post behind the camera would be missed.
        val middle = yaw(picture.width / 2)
        val place = middle + turnBetween(middle.toFloat(), yaw.toFloat())
        val places = column(place - aside).roundToInt()..column(place + aside).roundToInt()
        if (places.first < REACH || places.last >= picture.width - REACH) return emptyList()
        // Lines may be a little off as well.
        val free = (0 until picture.height).filter { y -> turns.lines.none { abs(pitch(y) - it) < 2.5 } }
        return follow("Post at $yaw", free, picture.width, places) { y, x -> 255 - smooth(picture.height, y) { at(x, it) } }
    }

    /** The mean of five pixels along a line, which leaves less noise. */
    private fun smooth(size: Int, at: Int, value: (Int) -> Float) =
        (at - 2..at + 2).sumOf { value(it.coerceIn(0, size - 1)).toDouble() }.toFloat() / 5

    /**
     * Follows something bright from step to step, at first among [places] of [size]. It is judged against what is on either side of it, so that dark
     * corners do not matter.
     */
    private fun follow(
        name: String,
        steps: Iterable<Int>,
        size: Int,
        places: IntRange,
        value: (Int, Int) -> Float,
    ): List<Double> {
        var near = -1
        return steps.map { step ->
            if (near < 0) {
                near = places.filter { it in 5 until size - 5 }.maxBy { place -> (-4..4).sumOf { value(step, place + it).toDouble() } }
            }
            val around = (near - REACH).coerceAtLeast(0)..(near + REACH).coerceAtMost(size - 1)
            val values = around.map { value(step, it) }
            val peak = values.max()
            val sides = maxOf(values.take(3).max(), values.takeLast(3).max())
            assertTrue("$name is lost at $step, $near: $peak beside $sides", peak - sides > CLEAR)
            // Only the upper half counts, where what is behind it does not show.
            val least = sides + (peak - sides) / 2
            val total = values.sumOf { (it - least).coerceAtLeast(0f).toDouble() }
            val middle = around.zip(values) { place, it -> place * (it - least).coerceAtLeast(0f).toDouble() }.sum() / total
            near = middle.roundToInt()
            assertTrue("$name is at $near in $step, not in $places", near in places)
            middle
        }
    }

    /**
     * How far a square of [SQUARE] pixels is off from what is [drawn], on average. Being a few pixels aside is
     * judged by other tests.
     */
    fun difference(x: Int, y: Int, drawn: FloatArray): Double {
        var least = Double.MAX_VALUE
        for (down in -1..1) for (aside in -ASIDE..ASIDE) {
            if (x + aside < 0 || x + aside + SQUARE > picture.width || y + down < 0 || y + down + SQUARE > picture.height) continue
            var sum = 0.0
            for (dy in 0 until SQUARE) for (dx in 0 until SQUARE) {
                sum += abs(at(x + dx, y + dy) - drawn[(y + dy + down) * picture.width + x + dx + aside])
            }
            least = minOf(least, sum / (SQUARE * SQUARE))
            if (least < FITS) return least
        }
        return least
    }

    /** What [columns] of the panorama should show, with a [walker] at a yaw. */
    fun drawn(walker: Double? = null, columns: IntRange = 0 until picture.width): FloatArray {
        val into = FloatArray(luma.size)
        inParallel(picture.height) { y ->
            for (x in columns) {
                if (x in 0 until picture.width) into[y * picture.width + x] = turns.luma(yaw(x), pitch(y), walker, null).toFloat()
            }
        }
        return into
    }

    companion object {
        /** A line or post is looked for this many pixels around its last place, and is about 10 wide. */
        private const val REACH = 11

        /** What a line must at least be brighter than what is around it, in levels. */
        private const val CLEAR = 15

        /** Pictures are compared in squares of this size, which may be this many pixels aside. */
        const val SQUARE = 8
        private const val ASIDE = 7

        /** In levels, a difference that needs no further search. */
        private const val FITS = 3.0
    }
}

/** Lines and posts move by at most [most] pixels within 8, over the whole height and width. */
internal fun Seen.checkLines(name: String, most: Double, leastLines: Int = minOf(3, turns.lines.size)) {
    var seenLines = 0
    for (line in turns.lines) {
        // What is close to the border may be cut off.
        if (pitch(0) < line + 3 || pitch(picture.height - 1) > line - 3) continue
        seenLines++
        val jump = line(line).jump()
        assertTrue("$name: the line at $line jumps by $jump", jump <= most)
    }
    var posts = 0
    for (post in turns.posts) {
        val middles = post(post).ifEmpty { continue }
        posts++
        val jump = middles.jump()
        assertTrue("$name: the post at $post jumps by $jump", jump <= most)
    }
    assertTrue("$name shows $seenLines lines and $posts posts", seenLines >= leastLines && posts >= 8)
}
