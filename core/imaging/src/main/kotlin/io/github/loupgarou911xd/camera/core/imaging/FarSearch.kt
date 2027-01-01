// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.core.imaging

import kotlin.math.sqrt

/**
 * Finds places where a photo could belong, however far they are from where the motion data see it. It tries every
 * movement on very small copies. With level lines at even distances several places fit nearly as well, so it names more
 * than one, and larger copies must decide.
 */
internal class FarSearch(there: Placer.Copy, private val shrink: Int) {
    private val there = Tiny(there, shrink)

    /** Moves the photo by [dx] columns to the right and [dy] rows down, in pixels of the copies that were passed in. */
    class Move(val photo: Int, val dx: Int, val dy: Int, val fits: Float)

    /**
     * The best moves of up to [reach] pixels, the best one first, or none if the photo shows something else. The
     * [photos] are the same photo drawn in several ways, such as with one roll after the other.
     */
    suspend fun find(photos: List<Placer.Copy>, reach: Int, most: Int): List<Move> {
        val steps = reach / shrink
        val side = 2 * steps + 1
        val fits = List(photos.size) { FloatArray(side * side) }
        val tiny = photos.map { Tiny(it, shrink) }
        inRows(photos.size * side) { part ->
            for (i in part) for (dx in -steps..steps) {
                fits[i / side][i % side * side + dx + steps] = tiny[i / side].fits(dx, i % side - steps)
            }
        }
        val moves = mutableListOf<Move>()
        for (photo in photos.indices) for (y in 0 until side) for (x in 0 until side) {
            val here = fits[photo][y * side + x]
            val isPeak = here > 0 && (maxOf(photo - 1, 0)..minOf(photo + 1, photos.lastIndex)).all { p ->
                (maxOf(y - 1, 0)..minOf(y + 1, side - 1)).all { v ->
                    (maxOf(x - 1, 0)..minOf(x + 1, side - 1)).all { fits[p][v * side + it] <= here }
                }
            }
            if (isPeak) moves += Move(photo, (x - steps) * shrink, (y - steps) * shrink, here)
        }
        val least = maxOf(BELONGS, (moves.maxOfOrNull { it.fits } ?: 0f) / 2)
        return moves.filter { it.fits >= least }.sortedByDescending { it.fits }.take(most)
    }

    /** From -1 to 1, or 0 if too little is shared to tell. */
    private fun Tiny.fits(dx: Int, dy: Int): Float {
        val base = there
        val columns = maxOf(base.left, left + dx) until minOf(base.left + base.width, left + dx + width)
        var both = 0f
        var squares = 0f
        var count = 0
        for (y in maxOf(0, dy) until minOf(height, height + dy)) {
            val a = y * base.width - base.left
            val b = (y - dy) * width - left - dx
            for (x in columns) {
                val valueA = base.values[a + x]
                val valueB = values[b + x]
                // What is not known is exactly 0.
                if (valueA == 0f || valueB == 0f) continue
                both += valueA * valueB
                squares += valueA * valueA + valueB * valueB
                count++
            }
        }
        return if (count < LEAST) 0f else 2 * both / squares
    }

    /** A copy that is [by] times smaller still. Each value says how much brighter a place is than its surroundings. */
    private class Tiny(copy: Placer.Copy, by: Int) {
        val left = Math.floorDiv(copy.left + by - 1, by)
        val width = maxOf(0, Math.floorDiv(copy.left + copy.luma.width, by) - left)
        val height = copy.luma.height / by
        val values = FloatArray(width * height)

        init {
            val levels = FloatArray(width * height)
            for (x in 0 until width) {
                val from = (left + x) * by - copy.left
                val top = Math.floorDiv((from until from + by).maxOf { copy.spans.top[it] } + by - 1, by)
                val bottom = Math.floorDiv((from until from + by).minOf { copy.spans.bottom[it] }, by)
                for (y in maxOf(top, 0) until minOf(bottom, height)) {
                    var sum = 0
                    for (row in y * by until (y + 1) * by) for (i in from until from + by) {
                        sum += copy.luma.data[row * copy.luma.width + i].toInt() and 0xFF
                    }
                    // One more, because 0 means that nothing is known.
                    levels[y * width + x] = sum.toFloat() / (by * by) + 1
                }
            }
            for (y in 0 until height) for (x in 0 until width) {
                val here = levels[y * width + x]
                if (here == 0f) continue
                var sum = 0f
                var squares = 0f
                var count = 0
                for (row in maxOf(0, y - AROUND)..minOf(height - 1, y + AROUND)) {
                    for (i in row * width + maxOf(0, x - AROUND)..row * width + minOf(width - 1, x + AROUND)) {
                        val value = levels[i]
                        if (value == 0f) continue
                        sum += value
                        squares += value * value
                        count++
                    }
                }
                val mean = sum / count
                val spread = (squares / count - mean * mean).coerceAtLeast(0f)
                values[y * width + x] = (here - mean) / sqrt(spread + CALM)
            }
        }
    }

    companion object {
        private const val AROUND = 4
        private const val LEAST = 100

        /** Photos of something else fit by up to 0.2, those that belong here by 0.5 or more. */
        private const val BELONGS = 0.3f

        /** In levels, squared: a contrast below this counts less. */
        private const val CALM = 4f

        /** The tiny copies have from this many up to twice as many pixels for each radian. */
        private const val FINE = 100f

        fun shrinkFor(pixelsPerRadian: Float): Int {
            var shrink = 1
            while (pixelsPerRadian / (shrink * 2) >= FINE) shrink *= 2
            return shrink
        }
    }
}
