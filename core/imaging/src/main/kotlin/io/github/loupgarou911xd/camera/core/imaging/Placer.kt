// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.core.imaging

import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.tan

/**
 * Finds where a photo belongs, by comparing small copies of it and of what it has to fit. The motion data say where to
 * begin, and decide wherever nothing can be recognised or where several places fit alike.
 */
internal class Placer(
    private val cylinder: Cylinder,
    /** Copies are this many times smaller. */
    private val shrink: Int = shrinkFor(cylinder.pixelsPerRadian),
) {
    /** One pixel here is the middle of a square of [shrink] by [shrink] pixels there. */
    private val small = Cylinder(cylinder.pixelsPerRadian / shrink, cylinder.height / shrink, cylinder.pitch)

    /** Those squares start at a whole number, so their middles are a little aside from the columns of [small]. */
    private val aside = Math.toDegrees((shrink - 1) / 2.0 / cylinder.pixelsPerRadian).toFloat()

    /** Brightness on the [small] cylinder, from its column [left] on. */
    class Copy(val left: Int, val luma: Luma, val spans: Spans)

    /** A photo in the size that is needed here, without its colour. */
    class SmallPhoto(val picture: YuvPicture, val shrink: Int)

    /** For judging many places, with half as many pixels in each direction. */
    private val rough by lazy { Placer(cylinder, shrink * 2) }

    suspend fun smaller(picture: YuvPicture) = SmallPhoto(smaller(picture, shrink), shrink)

    private suspend fun smaller(picture: YuvPicture, shrink: Int): YuvPicture {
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
        return YuvPicture(width, height, ByteBuffer.wrap(luma), width, grey, grey, 0, 1)
    }

    suspend fun draw(photo: SmallPhoto, view: View): Copy {
        val piece = small.project(photo.picture, view.focalPixels / shrink, view.attitude.turned(-aside))
        return Copy(piece.left, piece.luma, Spans.of(piece.known, piece.luma.width, piece.luma.height))
    }

    /** What the [canvas] shows from the column [from] until [to] of the cylinder. */
    suspend fun copy(canvas: Canvas, from: Int, to: Int): Copy {
        val all = Copy(canvas.left, Luma(canvas.width, canvas.height, canvas.luma), canvas.spans)
        return smaller(all, shrink, maxOf(from, canvas.from), minOf(to, canvas.to))
    }

    /** The part of a copy from the column [from] until [to], [by] times smaller. */
    private suspend fun smaller(copy: Copy, by: Int, from: Int, to: Int): Copy {
        val left = Math.floorDiv(from + by - 1, by)
        val width = maxOf(0, Math.floorDiv(to, by) - left)
        val luma = Luma(width, copy.luma.height / by, ByteArray(width * (copy.luma.height / by)))
        val first = left * by - copy.left
        inRows(luma.height) { rows ->
            for (y in rows) for (x in 0 until width) {
                var sum = 0
                for (row in y * by until (y + 1) * by) {
                    val at = row * copy.luma.width + first + x * by
                    for (i in at until at + by) sum += copy.luma.data[i].toInt() and 0xFF
                }
                luma.data[y * width + x] = ((sum + by * by / 2) / (by * by)).toByte()
            }
        }
        val spans = Spans(width)
        for (x in 0 until width) {
            val columns = first + x * by until first + (x + 1) * by
            spans.top[x] = Math.floorDiv(columns.maxOf { copy.spans.top[it] } + by - 1, by)
            spans.bottom[x] = Math.floorDiv(columns.minOf { copy.spans.bottom[it] }, by)
        }
        return Copy(left, luma, spans)
    }

    /**
     * The view of a [photo] that fits [base], or null if too little of it is shared or if it fits nowhere. [base] draws
     * what the photo has to fit, for a focal length, and [before] tells how the photo before was drawn for that. [guess]
     * is what the motion data say, and [focalSureness] how sure its focal length is.
     */
    suspend fun place(
        photo: SmallPhoto,
        guess: View,
        focalSureness: Double,
        before: (Float) -> View,
        base: suspend (Float) -> Copy,
    ): Fitted? {
        val search = Search(photo, guess, focalSureness, before, base = base)
        val near = search.from(guess)
        // Other places are of interest only if this one is doubtful, far away or fits badly.
        val found = if (near != null && near.isGood && near.cost(guess) < GOOD) near else search.elsewhere(near)
        val best = if (found != null && found.isPlausible && isNear(found.view, guess)) {
            found
        } else {
            // Perhaps only somebody who walks along fits there. The level lines do not walk, so height and roll are kept.
            val like = (found?.view ?: guess).attitude
            val start = View(Attitude.of(guess.attitude.yaw, like.pitch, like.roll), guess.focalPixels)
            // What is left is too little to measure the lens by.
            val rest = Search(photo, guess, FIXED, before, isCrowded = true, base).from(start)
                ?.let { Place(Fitted(it.view, focalSureness), it.pair) }
            val least = if (found?.isPlausible == true) CLEARLY else 0f
            val isBetter = rest != null && rest.isGoodWithoutCrowd &&
                (found == null || rest.costWithoutCrowd(guess) < found.costWithoutCrowd(guess) - least)
            // Lines would break if something else is there. A little of it may be somebody who has moved.
            if (isBetter) rest else found?.takeIf { it.isPlausible || it.isGoodWithoutCrowd }
        }
        return best?.fitted?.takeIf { compare(photo, it.view, base, ENOUGH) != null }
    }

    /** Somewhere to draw the photo, and how it looks there. */
    private class Place(val fitted: Fitted, val pair: Pair) {
        val view get() = fitted.view

        /** If hardly anything speaks against it, a high mismatch only comes from the little that can be seen. */
        val isPlausible get() = pair.mismatch < MOST_MISMATCH || pair.doubt < GOOD / 2
        val isGood get() = pair.doubt < GOOD && pair.mismatch < SURE

        /** What speaks against it. Going far away from where the motion data see the photo must be worth it. */
        fun cost(guess: View) = pair.doubt + AWAY * far(fitted.view, guess) + if (isPlausible) 0f else 1f

        /** For choosing between places that were found. In a pale room the doubt is low nearly everywhere. */
        fun fullCost(guess: View) = cost(guess) + FITTING * pair.mismatch

        /** The same without the columns where somebody may be walking. What is left shows little, so more is allowed. */
        val isGoodWithoutCrowd get() = pair.restDoubt < REST_DOUBT && pair.restMismatch < REST_MISMATCH
        fun costWithoutCrowd(guess: View) =
            pair.restDoubt + AWAY * far(fitted.view, guess) + FITTING * pair.restMismatch
    }

    /** Where else the photo could belong, in the whole range in which motion data can be wrong. */
    private suspend fun farPlaces(photo: SmallPhoto, guess: View, there: Copy): List<View> {
        val tried = ROLLS.map { roll ->
            View(Attitude.of(guess.attitude.yaw, guess.attitude.pitch, guess.attitude.roll + roll), guess.focalPixels)
        }
        val drawn = tried.map { draw(photo, it) }
        val degree = Math.toRadians(1.0).toFloat() * small.pixelsPerRadian
        val moves = FarSearch(there, FarSearch.shrinkFor(small.pixelsPerRadian)).find(drawn, (FURTHEST * degree).toInt(), PLACES)
            // Where all lines are parallel, nobody knows how far to go along them, so not at all is likely.
            .flatMap { listOf(it.photo to (it.dx to it.dy), it.photo to (0 to it.dy), it.photo to (it.dx to 0)) }.distinct()
        val flat = cos(Math.toRadians(guess.attitude.pitch.toDouble())).toFloat()
        return moves.map { (roll, move) ->
            val was = tried[roll].attitude
            val (dx, dy) = move
            View(Attitude.of(was.yaw + dx / degree, was.pitch - dy / degree * flat * flat, was.roll), guess.focalPixels)
        }.filter { isPossible(it, guess) }
    }

    /** The search for the place of one [photo]. If it [isCrowded], the columns where most can be recognised say nothing. */
    private inner class Search(
        private val photo: SmallPhoto,
        private val guess: View,
        private val focalSureness: Double,
        private val before: (Float) -> View,
        private val isCrowded: Boolean = false,
        private val base: suspend (Float) -> Copy,
    ) {
        private val Place.misfit get() = if (isCrowded) pair.restMismatch else pair.mismatch
        private val Place.toll get() = if (isCrowded) costWithoutCrowd(guess) else cost(guess)

        suspend fun from(start: View): Place? {
            val pair = compare(photo, start, base, ENOUGH / 2) ?: return null
            if (isCrowded && pair.restDoubt > HOPELESS) return null
            return improve(Place(Fitted(start, focalSureness), pair))
        }

        /**
         * The best place anywhere, or the one that is [near]. With level lines at even distances there are many places
         * where most of the picture meets. So all are judged on smaller copies, beginning with those that the motion
         * data find likely, until one is good.
         */
        suspend fun elsewhere(near: Place?): Place? {
            val there = base(guess.focalPixels)
            val half = smaller(there, 2, there.left, there.left + there.luma.width)
            val same = before(guess.focalPixels)
            val search = rough.Search(SmallPhoto(smaller(photo.picture, 2), photo.shrink * 2), guess, FIXED, { same }) { half }
            var best = near
            val doubtful = mutableListOf<Place>()
            for (start in farPlaces(photo, guess, there).sortedBy { far(it, guess) }) {
                val place = search.from(start) ?: continue
                if (!place.isGood) {
                    doubtful += place
                    continue
                }
                best = better(best, place)
                if (best?.isGood == true) return best
            }
            for (place in doubtful.sortedBy { it.fullCost(guess) }.take(CHANCES)) best = better(best, place)
            return best
        }

        /** Looks closely at a [place] that was found on smaller copies. */
        private suspend fun better(best: Place?, place: Place): Place? {
            val found = from(View(place.fitted.view.attitude, guess.focalPixels)) ?: return best
            return if (best == null || found.fullCost(guess) < best.fullCost(guess)) found else best
        }

        /** Moves the photo in small steps, as long as none makes it fit worse. */
        private suspend fun improve(start: Place): Place {
            var best = start
            val crowd = if (isCrowded) Crowd.busiest(start.pair.there, start.pair.here, small.pixelsPerRadian) else IntRange.EMPTY
            suspend fun moveTo(next: Fitted, isFar: Boolean): Boolean {
                if (!isPossible(next.view, guess)) return false
                val pair = compare(photo, next.view, base, ENOUGH / 2) ?: return false
                val place = Place(next, pair)
                // Near the best place the mismatch hardly changes, but the focal length still gets better.
                if (place.misfit >= best.misfit + ALIKE) return false
                // Going far away without fitting much better only follows noise.
                if (isFar && place.toll >= best.toll + ALIKE) return false
                best = place
                return true
            }
            // First over large distances.
            val pair = start.pair
            // The aligner takes the surroundings along with what it recognises, so there must be nothing of the crowd.
            fun calm(all: Pyramid) = Crowd.without(crowd, all.levels[0])
            val shifts = if (isCrowded) {
                Aligner.align(Pyramid.of(calm(pair.there)), Pyramid.of(calm(pair.here)))
            } else {
                Aligner.align(pair.there, pair.here)
            }
            val view = start.fitted.view
            val structure = Structure.of(pair.there, shifts)
            val without = pair.area.left + crowd.first..pair.area.left + crowd.last
            moveTo(fit(pair, shifts, structure, before(view.focalPixels), view, guess, focalSureness, without), isFar = true)
            // Then the last bit, in small steps.
            for (step in 1..MOST_STEPS) {
                val was = best.misfit
                val now = best.fitted.view
                val fine = FineShifts.of(best.pair.there, best.pair.here)
                if (!moveTo(fit(best.pair, fine, before(now.focalPixels), now, guess, focalSureness, without), isFar = false)) break
                if (step >= STEPS && best.misfit > was - ALIKE) break
            }
            return best
        }
    }

    /**
     * What the photo and the panorama show of the same [area], in columns of the [small] cylinder. The rest is what is
     * left without the columns that fit worst, where somebody may be walking.
     */
    private class Pair(
        val area: Area,
        val there: Pyramid,
        val here: Pyramid,
        val mismatch: Float,
        val doubt: Float,
        val restMismatch: Float,
        val restDoubt: Float,
    )

    /** Null if less than [enough] of the photo's width is shared. */
    private suspend fun compare(photo: SmallPhoto, view: View, base: suspend (Float) -> Copy, enough: Float): Pair? {
        val there = base(view.focalPixels)
        val here = draw(photo, view)
        if (share(there, here) < enough) return null
        val area = overlap(there, here) ?: return null
        val a = there.luma.cut(area, area.left - there.left)
        val b = here.luma.cut(area, area.left - here.left)
        val noise = NoiseModel.estimate(a)
        val mismatch = Mismatch.columns(a, b, noise)
        val doubt = Doubt.columns(a, b, noise)
        val crowd = Crowd.highest(doubt, Doubt.TILE, small.pixelsPerRadian)
        return Pair(
            area,
            Pyramid.of(a),
            Pyramid.of(b),
            mismatch.all,
            doubt.average().toFloat(),
            mismatch.without(crowd),
            doubt.filterIndexed { i, _ -> i !in crowd }.average().toFloat(),
        )
    }

    private fun isNear(view: View, guess: View) = abs(turnBetween(view.attitude.yaw, guess.attitude.yaw)) < NEAR

    /** Motion data are never very wrong. */
    private fun isPossible(view: View, guess: View) =
        distance(view, guess) < FURTHEST &&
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

    private fun fit(
        pair: Pair,
        shifts: TileShifts,
        structure: Structure,
        before: View,
        drawn: View,
        guess: View,
        focalSureness: Double,
        crowd: IntRange,
    ): Fitted {
        val fit = TurnFit(shifts.dx.size)
        for (i in shifts.dx.indices) {
            // The last points lie beyond the border, but what was compared for them does not.
            val x = minOf(i % shifts.columns * shifts.tile, pair.area.width - 1).toFloat()
            val y = minOf(i / shifts.columns * shifts.tile, pair.area.height - 1).toFloat()
            fit.put(i, pair.area.left + x, pair.area.top + y, shifts.dx[i], shifts.dy[i])
            if ((pair.area.left + x).toInt() in crowd) continue
            fit.xx[i] = structure.xx[i] * ROUGHLY
            fit.xy[i] = -structure.xy[i] * ROUGHLY
            fit.yy[i] = structure.yy[i] * ROUGHLY
        }
        return fit.fit(before, drawn, guess, focalSureness, 1.0 / small.pixelsPerRadian, LOOSE)
    }

    /** The [crowd] are columns that say nothing. */
    private fun fit(
        pair: Pair,
        shifts: FineShifts,
        before: View,
        drawn: View,
        guess: View,
        focalSureness: Double,
        crowd: IntRange,
    ): Fitted {
        val fit = TurnFit(shifts.dx.size)
        for (i in shifts.dx.indices) {
            val x = FineShifts.FIRST + i % shifts.columns * FineShifts.TILE
            val y = FineShifts.FIRST + i / shifts.columns * FineShifts.TILE
            fit.put(i, pair.area.left + x, pair.area.top + y, shifts.dx[i], shifts.dy[i])
            if ((pair.area.left + x).toInt() in crowd) continue
            fit.xx[i] = CAREFULLY * shifts.xx[i].toDouble()
            fit.xy[i] = -CAREFULLY * shifts.xy[i].toDouble()
            fit.yy[i] = CAREFULLY * shifts.yy[i].toDouble()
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
        private const val MOST_STEPS = 8

        /** In degrees, and as a share of the focal length. */
        private const val FURTHEST = 6f
        private const val MOST_ZOOM = 0.08f

        /** The turns in roll that are tried at first, in degrees, and how many places are looked at closely. */
        private val ROLLS = listOf(-4f, -2f, 0f, 2f, 4f)
        private const val PLACES = 32

        /** If none of them is good, this many are looked at closely all the same. */
        private const val CHANCES = 2

        /** With less [Doubt] than this, a place is good. */
        private const val GOOD = 0.2f

        /** With more [Mismatch] than this it is worth looking for a better place, and how much it then counts. */
        private const val SURE = 0.1f
        private const val FITTING = 0.3f

        /**
         * The same for what is left without somebody who walks. With 0.1, 1 of 12 turns in front of a plain wall ended
         * early, and with 0.15, 2 of 33 photos of something else were taken in a pale room, instead of none.
         */
        private const val REST_DOUBT = 0.12f

        /** With 0.35, 1 of 12 turns in front of faint texture ended early. Real photos of something else had 0.96 or more. */
        private const val REST_MISMATCH = 0.45f

        /** With more of it no small movement helps. */
        private const val HOPELESS = 0.3f

        /** In degrees: this close to where the motion data see a photo, nobody is taken for a walker. */
        private const val NEAR = 2f

        /**
         * What the place without a walker must be better by than one that fits as a whole. With 0, twice as many photos
         * were wrong in a pale room, 8 of 289, and with 0.05, 10 instead of 2 of 528 went along with the walker.
         */
        private const val CLEARLY = 0.02f

        /** What a place must fit better by for each degree that it is further from where the motion data see the photo. */
        private const val AWAY = 0.02f

        /** Differences in the [Mismatch] below this say nothing. */
        private const val ALIKE = 0.01f

        /** With more [Mismatch] than this, a photo shows something else. */
        private const val MOST_MISMATCH = 0.4f

        /** All angles between two views together, in degrees. */
        private fun far(a: View, b: View) = hypot(
            hypot(turnBetween(a.attitude.yaw, b.attitude.yaw), a.attitude.pitch - b.attitude.pitch),
            turnBetween(a.attitude.roll, b.attitude.roll),
        )

        /** The largest of the angles between two views, in degrees. */
        private fun distance(a: View, b: View) = maxOf(
            abs(turnBetween(a.attitude.yaw, b.attitude.yaw)),
            abs(a.attitude.pitch - b.attitude.pitch),
            abs(turnBetween(a.attitude.roll, b.attitude.roll)),
        )

        /** The sureness of a point that the aligner has found, which is usually off by half a pixel. */
        private const val ROUGHLY = 4.0

        /** The squares of [FineShifts] err together where the lens bends straight lines, so all of them prove less. */
        private const val CAREFULLY = 0.1

        /** Where points begin to count less, in pixels, over large distances and over small ones. */
        private const val LOOSE = 12.0
        private const val CLOSE = 3.0

        /** A sureness beyond which nothing changes. */
        const val FIXED = 1e12

        /** The height of the cylinder must be four times a multiple of this. */
        fun shrinkFor(pixelsPerRadian: Float): Int {
            var shrink = 1
            while (pixelsPerRadian / (shrink * 2) >= FINE) shrink *= 2
            return shrink
        }
    }
}
