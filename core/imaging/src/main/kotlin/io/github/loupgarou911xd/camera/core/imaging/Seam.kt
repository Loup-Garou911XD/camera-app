// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.core.imaging

import kotlin.math.abs

/**
 * Where two pictures are cut that overlap in [area], and what they differ by there. There is one value for each two
 * rows of pixels, like for colours. [columns] are the first ones of the cylinder right of the seam.
 */
internal class Seam(val area: Area, val columns: IntArray) {
    /** How far the second picture is apart. */
    val dx = FloatArray(columns.size)
    val dy = FloatArray(columns.size)

    /** How many times brighter it is, and how much more of each colour it has. */
    val gain = FloatArray(columns.size)
    val moreU = FloatArray(columns.size)
    val moreV = FloatArray(columns.size)

    /** The place in these lists for a row of the cylinder. Beyond the overlap they go on evenly. */
    fun at(y: Int) = ((y - area.top) / 2).coerceIn(0, columns.size - 1)
}

/** Looks for the best seam between a [canvas] and a [piece] in an [area] that both show, and changes neither. */
internal class SeamPlanner(
    private val canvas: Canvas,
    private val piece: Piece,
    private val area: Area,
    private val pixelsPerRadian: Float,
) {
    private val columns = area.width / 2
    private val rows = area.height / 2

    /** The two pictures in the overlap, at half size like their colours: brightness, u and v. The second is bent already. */
    private val old = Array(3) { ByteArray(columns * rows) }
    private val new = Array(3) { ByteArray(columns * rows) }

    suspend fun plan(): Seam {
        val own = Pyramid.of(cut(canvas.luma, canvas.left, canvas.width))
        val shifts = shifts(own)
        load(own, shifts)
        val light = Light.between(old[0], new[0], columns, rows)
        val seam = Seam(area, findSeam(light))
        measure(seam, shifts, light)
        return seam
    }

    private fun cut(from: ByteArray, left: Int, width: Int): Luma {
        val luma = Luma(area.width, area.height, ByteArray(area.width * area.height))
        for (y in 0 until area.height) {
            System.arraycopy(from, (area.top + y) * width + area.left - left, luma.data, y * area.width, area.width)
        }
        return luma
    }

    /** How far each part of the overlap is still apart. Unsure parts are moved like those around them, or not at all. */
    private suspend fun shifts(own: Pyramid): TileShifts {
        val other = Pyramid.of(cut(piece.luma.data, piece.left, piece.luma.width))
        val found = Aligner.align(own, other)
        val structure = Structure.of(own, found)
        val calm = TileShifts(found.tile, found.columns, found.rows, FloatArray(found.dx.size), FloatArray(found.dy.size))
        // In a plain area the aligner may follow noise far away. What is left here is never that much.
        val furthest = FURTHEST * pixelsPerRadian
        for (i in found.dx.indices) if (abs(found.dx[i]) > furthest || abs(found.dy[i]) > furthest) structure.forget(i)
        for (i in found.dx.indices) {
            var xx = UNSURE
            var xy = 0f
            var yy = UNSURE
            var x = 0f
            var y = 0f
            val column = i % found.columns
            val row = i / found.columns
            for (r in maxOf(row - 1, 0)..minOf(row + 1, found.rows - 1)) {
                for (c in maxOf(column - 1, 0)..minOf(column + 1, found.columns - 1)) {
                    val n = r * found.columns + c
                    val near = if (n == i) 1f else NEIGHBOUR
                    xx += near * structure.xx[n]
                    xy += near * structure.xy[n]
                    yy += near * structure.yy[n]
                    x += near * (structure.xx[n] * found.dx[n] + structure.xy[n] * found.dy[n])
                    y += near * (structure.xy[n] * found.dx[n] + structure.yy[n] * found.dy[n])
                }
            }
            val determinant = xx * yy - xy * xy
            calm.dx[i] = (yy * x - xy * y) / determinant
            calm.dy[i] = (xx * y - xy * x) / determinant
        }
        return calm
    }

    private suspend fun load(own: Pyramid, shifts: TileShifts) {
        own.levels[1].data.copyInto(old[0])
        val half = canvas.width / 2
        inRows(rows) { part ->
            for (row in part) {
                val from = (area.top / 2 + row) * half + (area.left - canvas.left) / 2
                System.arraycopy(canvas.u, from, old[1], row * columns, columns)
                System.arraycopy(canvas.v, from, old[2], row * columns, columns)
                for (column in 0 until columns) {
                    val dx = shifts.between(shifts.dx, column * 2 + 1f, row * 2 + 1f)
                    val dy = shifts.between(shifts.dy, column * 2 + 1f, row * 2 + 1f)
                    val x = area.left - piece.left + column * 2 + dx
                    val y = area.top + row * 2 + dy
                    val i = row * columns + column
                    // The average of four pixels lies between them.
                    new[0][i] = piece.luma.data.between(x + 0.5f, y + 0.5f, piece.luma.width, piece.luma.height).rounded()
                    new[1][i] = colour(piece.u, x, y).rounded()
                    new[2][i] = colour(piece.v, x, y).rounded()
                }
            }
        }
    }

    /** The colour of two by two pixels, of which the first is at ([x], [y]). */
    private fun colour(from: ByteArray, x: Float, y: Float) = from.between(x / 2, y / 2, piece.luma.width / 2, piece.luma.height / 2)

    private suspend fun findSeam(light: Light): IntArray {
        // Near the ends of the overlap there is no room to spread differences.
        val aside = maxOf(columns / SIDES, 1)
        val width = columns - 2 * aside
        val cost = FloatArray(width * rows)
        val costs = SeamCosts(old, new, columns, rows, light)
        inRows(rows) { part -> costs.find(part, aside, cost) }
        val found = SeamFinder.find(width, rows, cost)
        return IntArray(rows) { area.left + (found[it] + aside) * 2 }
    }

    /** What has to be evened out along the seam. */
    private fun measure(seam: Seam, shifts: TileShifts, light: Light) {
        // Sums for each row, and then for the rows around it: weight, old and new brightness, differences of colour.
        val sums = Array(5) { FloatArray(rows) }
        for (row in 0 until rows) {
            val middle = (seam.columns[row] - area.left) / 2
            seam.dx[row] = shifts.between(shifts.dx, middle * 2f, row * 2 + 1f)
            seam.dy[row] = shifts.between(shifts.dy, middle * 2f, row * 2 + 1f)
            for (x in maxOf(middle - SMOOTH / 4, 0) until minOf(middle + SMOOTH / 4, columns)) {
                val i = row * columns + x
                val a = old[0][i].toInt() and 0xFF
                val b = new[0][i].toInt() and 0xFF
                val apart = (a * light.at(x, row) - b) / (USUAL + a * USUAL_SHARE)
                // Edges and whatever has moved say nothing about the light.
                val weight = 1 / (1 + apart * apart)
                sums[0][row] += weight
                sums[1][row] += weight * a
                sums[2][row] += weight * b
                sums[3][row] += weight * ((new[1][i].toInt() and 0xFF) - (old[1][i].toInt() and 0xFF))
                sums[4][row] += weight * ((new[2][i].toInt() and 0xFF) - (old[2][i].toInt() and 0xFF))
            }
        }
        repeat(2) { for (i in sums.indices) sums[i] = smoothed(sums[i]) }
        for (row in 0 until rows) {
            // Next to black there is no telling how many times brighter something is.
            val expected = light.at((seam.columns[row] - area.left) / 2, row) * BLACK
            val gain = (sums[2][row] + expected * sums[0][row]) / (sums[1][row] + BLACK * sums[0][row])
            seam.gain[row] = gain.coerceIn(1 / MOST_GAIN, MOST_GAIN)
            seam.moreU[row] = sums[3][row] / sums[0][row]
            seam.moreV[row] = sums[4][row] / sums[0][row]
        }
    }

    private fun smoothed(values: FloatArray): FloatArray {
        val reach = SMOOTH / 4
        val into = FloatArray(values.size)
        var sum = 0f
        for (i in 0 until minOf(reach, values.size)) sum += values[i]
        for (i in values.indices) {
            if (i + reach < values.size) sum += values[i + reach]
            if (i - reach - 1 >= 0) sum -= values[i - reach - 1]
            into[i] = sum / (minOf(i + reach, values.lastIndex) - maxOf(i - reach, 0) + 1)
        }
        return into
    }

    private companion object {
        /** What pictures can be apart after they were placed, in radians: a little more than a degree. */
        const val FURTHEST = 0.02f

        /** What unsure places are drawn to not moving, and how much a neighbour counts, compared with a sure place. */
        const val UNSURE = 0.05f
        const val NEIGHBOUR = 0.25f

        /** Differences in light are evened out over this many pixels. */
        const val SMOOTH = 32

        /** The seam stays out of this part of the overlap at each end. */
        const val SIDES = 8

        /** Differences up to about this are noise: in levels, and as a share of the brightness. */
        const val USUAL = 4f
        const val USUAL_SHARE = 0.03f
        const val BLACK = 2f
        const val MOST_GAIN = 2f
    }
}

/** What it costs to cut two pictures at each place: [old] and [new] are brightness, u and v at half size. */
internal class SeamCosts(
    private val old: Array<ByteArray>,
    private val new: Array<ByteArray>,
    private val columns: Int,
    private val rows: Int,
    private val light: Light,
) {
    /** Writes the costs for a [part] of the rows to [cost], which leaves out [aside] columns at each end. */
    fun find(part: IntRange, aside: Int, cost: FloatArray) {
        val width = columns - 2 * aside
        val sums = IntArray(columns + 1)
        val above = IntArray(columns)
        for (row in part) {
            // The sum of a small area, which moves down with the rows.
            if (row == part.first) {
                for (r in maxOf(row - AROUND, 0)..minOf(row + AROUND, rows - 1)) addDifferences(r, 1, above)
            } else {
                if (row + AROUND < rows) addDifferences(row + AROUND, 1, above)
                if (row > AROUND) addDifferences(row - AROUND - 1, -1, above)
            }
            for (x in 0 until columns) sums[x + 1] = sums[x] + above[x]
            val high = minOf(row + AROUND, rows - 1) - maxOf(row - AROUND, 0) + 1
            for (x in 0 until width) {
                val from = maxOf(x + aside - AROUND, 0)
                val to = minOf(x + aside + AROUND + 1, columns)
                val difference = (sums[to] - sums[from]).toFloat() / ((to - from) * high)
                val fromMiddle = abs(2f * x / width - 1)
                // One large difference is worse than many small ones, so that the seam rather takes a long way around.
                cost[row * width + x] = difference + difference * difference / LARGE + fromMiddle * MIDDLE
            }
        }
    }

    private fun addDifferences(row: Int, sign: Int, into: IntArray) {
        for (x in 0 until columns) {
            val i = row * columns + x
            val brightness = (old[0][i].toInt() and 0xFF) * light.at(x, row) - (new[0][i].toInt() and 0xFF)
            val colour = abs((old[1][i].toInt() and 0xFF) - (new[1][i].toInt() and 0xFF)) +
                abs((old[2][i].toInt() and 0xFF) - (new[2][i].toInt() and 0xFF))
            into[x] += sign * (abs(brightness).toInt() + colour)
        }
    }

    private companion object {
        /** Differences are summed over this many places of half size around each. */
        const val AROUND = 2

        /** Above this many levels a difference counts more than twice. */
        const val LARGE = 8f

        /** What a seam at the end of the overlap costs more than one in the middle, in levels. */
        const val MIDDLE = 3f
    }
}
