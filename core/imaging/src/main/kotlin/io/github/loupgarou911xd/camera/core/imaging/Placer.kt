// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.core.imaging

import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.math.tan

/**
 * Finds where a photo belongs, by comparing small copies of it and of what it has to fit. The motion data say where to
 * begin, and decide wherever nothing can be recognised.
 */
internal class Placer(private val cylinder: Cylinder) {
    /** Copies are this many times smaller. */
    private val shrink = shrinkFor(cylinder.pixelsPerRadian)

    /** One pixel here is the middle of a square of [shrink] by [shrink] pixels there. */
    private val small = Cylinder(cylinder.pixelsPerRadian / shrink, cylinder.height / shrink, cylinder.pitch)

    /** Those squares start at a whole number, so their middles are a little aside from the columns of [small]. */
    private val aside = Math.toDegrees((shrink - 1) / 2.0 / cylinder.pixelsPerRadian).toFloat()

    /** Brightness on the [small] cylinder, from its column [left] on. */
    class Copy(val left: Int, val luma: Luma, val spans: Spans)

    /** A photo in the size that is needed here, without its colour. */
    class SmallPhoto(val picture: YuvPicture, val shrink: Int)

    suspend fun smaller(picture: YuvPicture): SmallPhoto {
        val width = picture.width / shrink / 2 * 2
        val height = picture.height / shrink / 2 * 2
        // The same is left out on both sides, so that the middle stays the middle.
        val left = (picture.width - width * shrink) / 2
        val top = (picture.height - height * shrink) / 2
        val luma = ByteArray(width * height)
        inRows(height) { rows ->
            val line = ByteArray(picture.width)
            val sums = IntArray(width)
            for (y in rows) {
                sums.fill(0)
                for (row in 0 until shrink) {
                    picture.y.copyRow(top + y * shrink + row, picture.yStride, 1, picture.width, line, 0, line)
                    var at = left
                    for (x in 0 until width) repeat(shrink) { sums[x] += line[at++].toInt() and 0xFF }
                }
                val area = shrink * shrink
                for (x in 0 until width) luma[y * width + x] = ((sums[x] + area / 2) / area).toByte()
            }
        }
        // Colour does not help here. All of it is read from one row.
        val grey = ByteBuffer.allocate(width / 2)
        return SmallPhoto(YuvPicture(width, height, ByteBuffer.wrap(luma), width, grey, grey, 0, 1), shrink)
    }

    suspend fun draw(photo: SmallPhoto, view: View): Copy {
        val piece = small.project(photo.picture, view.focalPixels / shrink, view.attitude.turned(-aside))
        return Copy(piece.left, piece.luma, Spans.of(piece.known, piece.luma.width, piece.luma.height))
    }

    /** What the [canvas] shows from the column [from] until [to] of the cylinder. */
    suspend fun copy(canvas: Canvas, from: Int, to: Int): Copy {
        val left = Math.floorDiv(maxOf(from, canvas.from) + shrink - 1, shrink)
        val width = maxOf(0, Math.floorDiv(minOf(to, canvas.to), shrink) - left)
        val luma = Luma(width, small.height, ByteArray(width * small.height))
        val first = left * shrink - canvas.left
        inRows(small.height) { rows ->
            for (y in rows) for (x in 0 until width) {
                var sum = 0
                for (row in y * shrink until (y + 1) * shrink) {
                    val at = row * canvas.width + first + x * shrink
                    for (i in at until at + shrink) sum += canvas.luma[i].toInt() and 0xFF
                }
                luma.data[y * width + x] = ((sum + shrink * shrink / 2) / (shrink * shrink)).toByte()
            }
        }
        val spans = Spans(width)
        for (x in 0 until width) {
            val columns = first + x * shrink until first + (x + 1) * shrink
            spans.top[x] = Math.floorDiv(columns.maxOf { canvas.spans.top[it] } + shrink - 1, shrink)
            spans.bottom[x] = Math.floorDiv(columns.minOf { canvas.spans.bottom[it] }, shrink)
        }
        return Copy(left, luma, spans)
    }

    /**
     * The view of a [photo] that fits [base], or null if too little of it is shared. [base] draws what the photo has to
     * fit, for a focal length, and [before] tells how the photo before was drawn for that. [guess] is what the motion
     * data say, and [focalSureness] how sure its focal length is.
     */
    suspend fun place(
        photo: SmallPhoto,
        guess: View,
        focalSureness: Double,
        before: (Float) -> View,
        base: suspend (Float) -> Copy,
    ): Fitted? {
        var best = Fitted(guess, focalSureness)
        var pair = compare(photo, guess, base, ENOUGH / 2) ?: return null
        // First over large distances. Without a clear gain, only noise was followed, and the motion data are better.
        val shifts = Aligner.align(pair.there, pair.here)
        val far = fit(pair, shifts, Structure.of(pair.there, shifts), before(guess.focalPixels), guess, focalSureness)
        if (isPossible(far.view, guess)) {
            val moved = compare(photo, far.view, base, ENOUGH / 2)
            if (moved != null && moved.difference < pair.difference * CLEARLY) {
                best = far
                pair = moved
            }
        }
        // Then the last bit, in small steps.
        repeat(STEPS) {
            val view = best.view
            val next = fit(pair, FineShifts.of(pair.there, pair.here), before(view.focalPixels), view, guess, focalSureness)
            if (!isPossible(next.view, guess)) return@repeat
            pair = compare(photo, next.view, base, ENOUGH / 2) ?: return@repeat
            best = next
        }
        return best.takeIf { compare(photo, it.view, base, ENOUGH) != null }
    }

    /** What the photo and the panorama show of the same [area], in columns of the [small] cylinder. */
    private class Pair(val area: Area, val there: Pyramid, val here: Pyramid) {
        val difference = there.levels[0].data.let { a ->
            val b = here.levels[0].data
            var sum = 0L
            for (i in a.indices) sum += abs((a[i].toInt() and 0xFF) - (b[i].toInt() and 0xFF))
            sum.toFloat() / a.size
        }
    }

    /** Null if less than [enough] of the photo's width is shared. */
    private suspend fun compare(photo: SmallPhoto, view: View, base: suspend (Float) -> Copy, enough: Float): Pair? {
        val there = base(view.focalPixels)
        val here = draw(photo, view)
        if (share(there, here) < enough) return null
        val area = overlap(there, here) ?: return null
        return Pair(
            area,
            Pyramid.of(there.luma.cut(area, area.left - there.left)),
            Pyramid.of(here.luma.cut(area, area.left - here.left)),
        )
    }

    /** Motion data are never very wrong. */
    private fun isPossible(view: View, guess: View) =
        abs(turnBetween(view.attitude.yaw, guess.attitude.yaw)) < FURTHEST &&
            abs(view.attitude.pitch - guess.attitude.pitch) < FURTHEST &&
            abs(turnBetween(view.attitude.roll, guess.attitude.roll)) < FURTHEST &&
            abs(view.focalPixels / guess.focalPixels - 1) < MOST_ZOOM

    private fun columns(there: Copy, here: Copy): IntRange {
        val from = maxOf(there.left, here.left)
        val to = minOf(there.left + there.luma.width, here.left + here.luma.width)
        return from until maxOf(from, to)
    }

    /** The share of the photo's width that the panorama has already. Columns count if a good part of them is there. */
    private fun share(there: Copy, here: Copy): Float {
        val columns = columns(there, here)
        val both = here.spans.shared(there.spans, there.left - here.left, columns.first - here.left..columns.last - here.left)
        val enough = small.height / 4
        fun Spans.count() = (0 until size).count { bottom[it] - top[it] >= enough }
        return both.count().toFloat() / maxOf(1, here.spans.count())
    }

    /** The largest area that both show, in columns of the [small] cylinder. */
    private fun overlap(there: Copy, here: Copy): Area? {
        val columns = columns(there, here)
        val both = here.spans.shared(there.spans, there.left - here.left, columns.first - here.left..columns.last - here.left)
        val area = both.largestArea() ?: return null
        if (area.width < LEAST || area.height < LEAST) return null
        return Area(columns.first + area.left, area.top, columns.first + area.right, area.bottom)
    }

    private fun Luma.cut(area: Area, left: Int) = Luma(
        area.width,
        area.height,
        ByteArray(area.width * area.height).also {
            for (y in 0 until area.height) {
                System.arraycopy(data, (area.top + y) * width + left, it, y * area.width, area.width)
            }
        },
    )

    private fun fit(pair: Pair, shifts: TileShifts, structure: Structure, before: View, guess: View, focalSureness: Double): Fitted {
        val fit = TurnFit(shifts.dx.size)
        for (i in shifts.dx.indices) {
            // The last points lie beyond the border, but what was compared for them does not.
            val x = minOf(i % shifts.columns * shifts.tile, pair.area.width - 1).toFloat()
            val y = minOf(i / shifts.columns * shifts.tile, pair.area.height - 1).toFloat()
            fit.put(i, pair.area.left + x, pair.area.top + y, shifts.dx[i], shifts.dy[i])
            fit.xx[i] = structure.xx[i] * ROUGHLY
            fit.xy[i] = -structure.xy[i] * ROUGHLY
            fit.yy[i] = structure.yy[i] * ROUGHLY
        }
        return fit.fit(before, guess, guess, focalSureness, 1.0 / small.pixelsPerRadian, LOOSE)
    }

    private fun fit(pair: Pair, shifts: FineShifts, before: View, drawn: View, guess: View, focalSureness: Double): Fitted {
        val fit = TurnFit(shifts.dx.size)
        for (i in shifts.dx.indices) {
            val x = FineShifts.FIRST + i % shifts.columns * FineShifts.TILE
            val y = FineShifts.FIRST + i / shifts.columns * FineShifts.TILE
            fit.put(i, pair.area.left + x, pair.area.top + y, shifts.dx[i], shifts.dy[i])
            fit.xx[i] = shifts.xx[i].toDouble()
            fit.xy[i] = -shifts.xy[i].toDouble()
            fit.yy[i] = shifts.yy[i].toDouble()
        }
        return fit.fit(before, drawn, guess, focalSureness, 1.0 / small.pixelsPerRadian, CLOSE)
    }

    /** Notes a place in pixels of the [small] cylinder, and how far it has moved. Heights grow upwards, rows downwards. */
    private fun TurnFit.put(i: Int, x: Float, y: Float, dx: Float, dy: Float) {
        val scale = small.pixelsPerRadian.toDouble()
        fromYaw[i] = x / scale + Math.toRadians(aside.toDouble())
        fromHeight[i] = tan(Math.toRadians(small.pitch.toDouble())) + ((small.height - 1) / 2.0 - y) / scale
        toYaw[i] = fromYaw[i] + dx / scale
        toHeight[i] = fromHeight[i] - dy / scale
    }

    companion object {
        /** A photo must share this part of its width with the panorama. */
        const val ENOUGH = 0.25f

        /** Smaller copies than this would not show enough. */
        private const val FINE = 500f
        private const val LEAST = 48
        private const val STEPS = 4

        /** In degrees, and as a share of the focal length. */
        private const val FURTHEST = 6f
        private const val MOST_ZOOM = 0.08f

        /** The share of the difference that may be left after a real improvement. */
        private const val CLEARLY = 0.97f

        /** The sureness of a point that the aligner has found, which is usually off by half a pixel. */
        private const val ROUGHLY = 4.0

        /** Where points begin to count less, in pixels, over large distances and over small ones. */
        private const val LOOSE = 12.0
        private const val CLOSE = 3.0

        /** The height of the cylinder must be twice a multiple of this. */
        fun shrinkFor(pixelsPerRadian: Float): Int {
            var shrink = 1
            while (pixelsPerRadian / (shrink * 2) >= FINE) shrink *= 2
            return shrink
        }
    }
}
