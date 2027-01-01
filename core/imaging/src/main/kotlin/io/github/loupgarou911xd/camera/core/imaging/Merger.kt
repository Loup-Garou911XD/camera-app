// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.core.imaging

import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * The result of a merge, with colour at half the size. Values are brightness from 0 to 255 times 256, to be
 * read without a sign.
 */
class MergedPicture(
    val width: Int,
    val height: Int,
    val y: ShortArray,
    val u: ShortArray,
    val v: ShortArray,
    /** How many shots each block of 8x8 pixels rests on, row by row. */
    val support: ByteArray,
)

/**
 * Lays shots over [base] and averages them. The picture is cut into blocks of 8x8 pixels. Each is moved as a
 * whole, and counts only if what differs from the base can be explained by noise. So whatever moved in the
 * scene comes from the base alone and leaves no second outline, or from most shots if they are to decide.
 */
class Merger(
    private val base: YuvPicture,
    private val pyramid: Pyramid,
    /** Whether most shots decide where something moved, instead of the base. */
    private val majority: Boolean = false,
    private val copy: (ShortArray) -> ShortArray = ShortArray::copyOf,
    private val memory: (Int) -> ShortArray = ::ShortArray,
) {
    private val width = base.width
    private val height = base.height
    private val half = base.width / 2
    private val halfHeight = base.height / 2
    private val columns = (width + BLOCK - 1) / BLOCK
    private val rows = (height + BLOCK - 1) / BLOCK

    /** 16 bits hold 16 shots of 8 bits with weights of up to 16. */
    private val y = ShortArray(width * height)
    private val u = ShortArray(half * halfHeight)
    private val v = ShortArray(half * halfHeight)

    /** One weight for each colour value and the four pixels that share it. */
    private val weight = ByteArray(half * halfHeight)
    private val otherU = ByteArray(half * halfHeight)
    private val otherV = ByteArray(half * halfHeight)
    private val line = ThreadLocal.withInitial { ByteArray(base.uvStride) }

    private val noise = NoiseModel.estimate(pyramid.levels[0])
    private val brightness = ByteArray(columns * rows)
    private val contrast = ByteArray(columns * rows)
    private val baseU = FloatArray(columns * rows)
    private val baseV = FloatArray(columns * rows)

    /** How much the colour values within a block of the base differ, by noise or by what they show. */
    private val spreadU = FloatArray(columns * rows)
    private val spreadV = FloatArray(columns * rows)
    private var isStarted = false
    private var votes: Majority? = null

    /** In how many blocks the majority may decide against the base. */
    internal val disputed get() = votes?.disputed ?: 0

    var shots = 1
        private set

    private val blocks = Blocks(columns * rows)

    private suspend fun start() {
        if (isStarted) return
        isStarted = true
        val luma = pyramid.levels[0].data
        inRows(height) { part ->
            for (i in part.first * width until (part.last + 1) * width) {
                y[i] = ((luma[i].toInt() and 0xFF) * BASE_WEIGHT).toShort()
            }
        }
        loadColour(base)
        inRows(halfHeight) { part ->
            for (i in part.first * half until (part.last + 1) * half) {
                u[i] = ((otherU[i].toInt() and 0xFF) * BASE_WEIGHT).toShort()
                v[i] = ((otherV[i].toInt() and 0xFF) * BASE_WEIGHT).toShort()
                weight[i] = BASE_WEIGHT.toByte()
            }
        }
        inRows(rows) { part ->
            for (row in part) for (column in 0 until columns) {
                describe(luma, column, row)
                val i = row * columns + column
                baseU[i] = averageColour(otherU, column, row, 0, 0)
                baseV[i] = averageColour(otherV, column, row, 0, 0)
                spreadU[i] = spread(otherU, column, row, baseU[i])
                spreadV[i] = spread(otherV, column, row, baseV[i])
            }
        }
        if (majority) {
            votes = try {
                Majority(width, height, brightness, noise, memory)
            } catch (_: OutOfMemoryError) {
                // The base decides, as without a majority.
                null
            }
        }
    }

    /** Of a block that is moved by whole colour values and lies within the picture. */
    private fun averageColour(colour: ByteArray, column: Int, row: Int, dx: Int, dy: Int): Float {
        val left = (column * CELLS).coerceAtMost(half - 1)
        val top = (row * CELLS).coerceAtMost(halfHeight - 1)
        val right = minOf(left + CELLS, half)
        val bottom = minOf(top + CELLS, halfHeight)
        var sum = 0
        for (cy in top until bottom) for (cx in left until right) {
            sum += colour[(cy + dy).coerceIn(0, halfHeight - 1) * half + (cx + dx).coerceIn(0, half - 1)].toInt() and 0xFF
        }
        return sum.toFloat() / ((right - left) * (bottom - top))
    }

    /** How bright a block of the base is, and how much structure it has beyond its noise. */
    private fun describe(luma: ByteArray, column: Int, row: Int) {
        var sum = 0
        var count = 0
        var low = 255
        var high = 0
        for (top in row * BLOCK until minOf((row + 1) * BLOCK, height - 1) step 2) {
            for (left in column * BLOCK until minOf((column + 1) * BLOCK, width - 1) step 2) {
                val at = top * width + left
                val four = (luma[at].toInt() and 0xFF) + (luma[at + 1].toInt() and 0xFF) +
                    (luma[at + width].toInt() and 0xFF) + (luma[at + width + 1].toInt() and 0xFF)
                sum += four
                count += 4
                low = minOf(low, four / 4)
                high = maxOf(high, four / 4)
            }
        }
        val i = row * columns + column
        val mean = if (count == 0) 0 else sum / count
        brightness[i] = mean.toByte()
        contrast[i] = (high - low - NOISE_SPREAD * noise.at(mean)).toInt().coerceIn(0, 255).toByte()
    }

    private suspend fun loadColour(picture: YuvPicture) = inRows(halfHeight) { part ->
        val buffer = line.get()!!
        for (row in part) {
            picture.u.copyRow(row, picture.uvStride, picture.uvPixelStride, half, otherU, row * half, buffer)
            picture.v.copyRow(row, picture.uvStride, picture.uvPixelStride, half, otherV, row * half, buffer)
        }
    }

    private fun spread(colour: ByteArray, column: Int, row: Int, average: Float): Float {
        val left = (column * CELLS).coerceAtMost(half - 1)
        val top = (row * CELLS).coerceAtMost(halfHeight - 1)
        val right = minOf(left + CELLS, half)
        val bottom = minOf(top + CELLS, halfHeight)
        var sum = 0f
        for (cy in top until bottom) for (cx in left until right) {
            val difference = (colour[cy * half + cx].toInt() and 0xFF) - average
            sum += difference * difference
        }
        return sqrt(sum / ((right - left) * (bottom - top)))
    }

    /** [otherPyramid] belongs to [other], which has the size of the base. */
    suspend fun add(other: YuvPicture, otherPyramid: Pyramid) {
        check(shots < MOST) { "Full" }
        start()
        val shifts = Aligner.align(pyramid, otherPyramid)
        val luma = otherPyramid.levels[0].data
        loadColour(other)
        inRows(rows) { part -> for (row in part) for (column in 0 until columns) compare(luma, shifts, column, row) }
        val usual = judge()
        inRows(rows) { part -> for (row in part) addRow(luma, row) }
        votes?.add(Majority.Shot(shots, luma, otherU, otherV, blocks, usual))
        shots++
    }

    /** Moves a block and takes its average difference from the base. */
    private fun compare(luma: ByteArray, shifts: TileShifts, column: Int, row: Int) {
        val i = row * columns + column
        val left = column * BLOCK
        val top = row * BLOCK
        val dx = Math.round(shifts.between(shifts.dx, left + BLOCK / 2, top + BLOCK / 2))
        val dy = Math.round(shifts.between(shifts.dy, left + BLOCK / 2, top + BLOCK / 2))
        blocks.dx[i] = dx.toShort()
        blocks.dy[i] = dy.toShort()
        val right = minOf(left + BLOCK, width)
        val bottom = minOf(top + BLOCK, height)
        if (left + dx < 0 || top + dy < 0 || right + dx > width || bottom + dy > height) {
            blocks.difference[i] = Float.NaN
            blocks.differenceU[i] = Float.NaN
            blocks.differenceV[i] = Float.NaN
            return
        }
        val own = pyramid.levels[0].data
        var sum = 0
        for (line in top until bottom) {
            var at = line * width + left
            var there = (line + dy) * width + left + dx
            repeat(right - left) { sum += (luma[there++].toInt() and 0xFF) - (own[at++].toInt() and 0xFF) }
        }
        blocks.difference[i] = sum.toFloat() / ((right - left) * (bottom - top))
        blocks.differenceU[i] = averageColour(otherU, column, row, dx shr 1, dy shr 1) - baseU[i]
        blocks.differenceV[i] = averageColour(otherV, column, row, dx shr 1, dy shr 1) - baseV[i]
    }

    private fun TileShifts.between(values: FloatArray, x: Int, y: Int): Float {
        val column = minOf(x / tile, columns - 2)
        val row = minOf(y / tile, rows - 2)
        val fx = x / tile.toFloat() - column
        val fy = y / tile.toFloat() - row
        val at = row * columns + column
        val top = values[at] * (1 - fx) + values[at + 1] * fx
        val bottom = values[at + columns] * (1 - fx) + values[at + columns + 1] * fx
        return top * (1 - fy) + bottom * fy
    }

    /** How many times more a block differs than still ones usually do. */
    private fun excess(differences: FloatArray, column: Int, row: Int, allowed: Float): Float {
        // A faint difference over a larger area is not noise either.
        var sum = 0f
        var count = 0
        for (r in maxOf(row - 1, 0)..minOf(row + 1, rows - 1)) {
            for (c in maxOf(column - 1, 0)..minOf(column + 1, columns - 1)) {
                sum += differences[r * columns + c]
                count++
            }
        }
        return maxOf(abs(differences[row * columns + column]) / allowed, abs(sum / count) / (allowed * AROUND))
    }

    /** Decides how far each block can be trusted. */
    private suspend fun judge(): Usual {
        val usual = Usual(
            usualDifference(blocks.difference, 1f / BLOCK) { it * SMEARED },
            usualDifference(blocks.differenceU, COLOUR_NOISE / CELLS) { MOST_COLOUR_NOISE },
            usualDifference(blocks.differenceV, COLOUR_NOISE / CELLS) { MOST_COLOUR_NOISE },
        )
        inRows(rows) { part ->
            for (row in part) for (column in 0 until columns) {
                val i = row * columns + column
                val bin = (brightness[i].toInt() and 0xFF) / BIN
                val structure = contrast[i].toInt() and 0xFF
                blocks.calm[i] = calm(
                    maxOf(
                        excess(blocks.difference, column, row, usual.y(bin, structure)),
                        // Something can move and be as bright as what is behind it.
                        excess(blocks.differenceU, column, row, usual.u(bin, structure, spreadU[i])),
                        excess(blocks.differenceV, column, row, usual.v(bin, structure, spreadV[i])),
                    ),
                )
            }
        }
        // The rim of something that moves may touch a block with a few pixels only.
        inRows(rows) { part ->
            for (row in part) for (column in 0 until columns) {
                var least = 1f
                for (r in maxOf(row - 1, 0)..minOf(row + 1, rows - 1)) {
                    for (c in maxOf(column - 1, 0)..minOf(column + 1, columns - 1)) {
                        val calm = blocks.calm[r * columns + c]
                        if (calm < RIM) least = 0f
                    }
                }
                blocks.trust[row * columns + column] = minOf(least, blocks.calm[row * columns + column])
            }
        }
        return usual
    }

    /**
     * How much still blocks of each brightness differ. Measured from the shots, because phones smear noise
     * over several pixels. [share] is what the average of a block leaves of the noise of one value.
     * Limited by [most], which gets the noise expected from the base, in case most of the picture is in motion.
     */
    private fun usualDifference(differences: FloatArray, share: Float, most: (Float) -> Float): FloatArray {
        val found = Array(256 / BIN) { FloatArray(SAMPLES) }
        val counts = IntArray(256 / BIN)
        val step = maxOf(1, columns * rows / (SAMPLES * 8)) or 1
        for (i in 0 until columns * rows step step) {
            val difference = differences[i]
            val bin = (brightness[i].toInt() and 0xFF) / BIN
            if (difference.isNaN() || counts[bin] == SAMPLES || (contrast[i].toInt() and 0xFF) > CALM_CONTRAST) continue
            found[bin][counts[bin]++] = abs(difference)
        }
        return FloatArray(256 / BIN) { bin ->
            val expected = noise.at(bin * BIN + BIN / 2) * sqrt(2f) * share
            if (counts[bin] < 30) return@FloatArray expected
            found[bin].sort(0, counts[bin])
            // The middle of the absolute values of random numbers is this share of their deviation.
            (found[bin][counts[bin] / 2] / 0.6745f).coerceIn(expected * 0.8f, maxOf(expected, most(expected)))
        }
    }

    private fun addRow(luma: ByteArray, row: Int) {
        for (cy in row * CELLS until minOf((row + 1) * CELLS, halfHeight)) {
            // Between the middles of the blocks, trust changes gradually.
            val fromTop = (cy + 0.5f) / CELLS - 0.5f
            val upper = fromTop.toInt().coerceIn(0, rows - 1)
            val lower = minOf(upper + 1, rows - 1)
            val fy = (fromTop - upper).coerceIn(0f, 1f)
            for (column in 0 until columns) {
                val i = row * columns + column
                val dx = blocks.dx[i].toInt()
                val dy = blocks.dy[i].toInt()
                val halfX = Math.floorDiv(dx + 1, 2)
                val halfY = Math.floorDiv(dy + 1, 2)
                val colourRow = (cy + halfY).coerceIn(0, halfHeight - 1) * half
                val top = (cy * 2 + dy).coerceIn(0, height - 1) * width
                val bottom = (cy * 2 + 1 + dy).coerceIn(0, height - 1) * width
                for (cx in column * CELLS until minOf((column + 1) * CELLS, half)) {
                    val fromLeft = (cx + 0.5f) / CELLS - 0.5f
                    val l = fromLeft.toInt().coerceIn(0, columns - 1)
                    val r = minOf(l + 1, columns - 1)
                    val fx = (fromLeft - l).coerceIn(0f, 1f)
                    val trust = (blocks.trust[upper * columns + l] * (1 - fx) + blocks.trust[upper * columns + r] * fx) * (1 - fy) +
                        (blocks.trust[lower * columns + l] * (1 - fx) + blocks.trust[lower * columns + r] * fx) * fy
                    val w = (trust * WEIGHT + 0.5f).toInt()
                    if (w == 0) continue
                    val x0 = (cx * 2 + dx).coerceIn(0, width - 1)
                    val x1 = (cx * 2 + 1 + dx).coerceIn(0, width - 1)
                    val at = cy * 2 * width + cx * 2
                    y[at] = (y[at] + w * (luma[top + x0].toInt() and 0xFF)).toShort()
                    y[at + 1] = (y[at + 1] + w * (luma[top + x1].toInt() and 0xFF)).toShort()
                    y[at + width] = (y[at + width] + w * (luma[bottom + x0].toInt() and 0xFF)).toShort()
                    y[at + width + 1] = (y[at + width + 1] + w * (luma[bottom + x1].toInt() and 0xFF)).toShort()
                    val c = cy * half + cx
                    val there = colourRow + (cx + halfX).coerceIn(0, half - 1)
                    u[c] = (u[c] + w * (otherU[there].toInt() and 0xFF)).toShort()
                    v[c] = (v[c] + w * (otherV[there].toInt() and 0xFF)).toShort()
                    weight[c] = (weight[c] + w).toByte()
                }
            }
        }
    }

    /** Ends the merge. Nothing can be added afterwards. */
    suspend fun finish(): MergedPicture {
        start()
        votes?.show(y, u, v, weight)
        votes = null
        inRows(halfHeight) { part ->
            for (cy in part) for (cx in 0 until half) {
                val c = cy * half + cx
                val w = weight[c].toInt() and 0xFF
                val at = cy * 2 * width + cx * 2
                y[at] = averaged(y[at], w)
                y[at + 1] = averaged(y[at + 1], w)
                y[at + width] = averaged(y[at + width], w)
                y[at + width + 1] = averaged(y[at + width + 1], w)
                u[c] = averaged(u[c], w)
                v[c] = averaged(v[c], w)
            }
        }
        val support = ByteArray(columns * rows) { i ->
            val cy = minOf(i / columns * CELLS + CELLS / 2, halfHeight - 1)
            val cx = minOf(i % columns * CELLS + CELLS / 2, half - 1)
            (((weight[cy * half + cx].toInt() and 0xFF) + WEIGHT / 2) / WEIGHT).toByte()
        }
        val plain = MergedPicture(width, height, y, u, v, support)
        if (shots < FEWEST_TO_SMOOTH || support.none { it * 2 < shots }) return plain
        return try {
            MergedPicture(
                width,
                height,
                smoothed(y, width, height, shrink = 2, tolerance = 2f),
                smoothed(u, half, halfHeight, shrink = 1, tolerance = 3f),
                smoothed(v, half, halfHeight, shrink = 1, tolerance = 3f),
                support,
            )
        } catch (_: OutOfMemoryError) {
            // A little more noise is better than no photo.
            plain
        }
    }

    private fun averaged(sum: Short, weight: Int) = (((sum.toInt() and 0xFFFF) * 256 + weight / 2) / weight).toShort()

    /**
     * Calms areas that rest on few shots, so that they do not stand out. Only values that differ by no more
     * than noise are mixed, which leaves edges alone.
     */
    private suspend fun smoothed(from: ShortArray, width: Int, height: Int, shrink: Int, tolerance: Float): ShortArray {
        val into = copy(from)
        val enough = shots * WEIGHT / 2
        inRows(height) { part ->
            for (row in part) for (column in 0 until width) {
                val w = weight[minOf(row / shrink, halfHeight - 1) * half + minOf(column / shrink, half - 1)].toInt() and 0xFF
                if (w >= enough) continue
                val at = row * width + column
                val own = from[at].toInt() and 0xFFFF
                val luma = y[minOf(row * (3 - shrink), this.height - 1) * this.width + minOf(column * (3 - shrink), this.width - 1)]
                val limit = (tolerance * 256 * noise.at((luma.toInt() and 0xFFFF) shr 8)).toInt()
                var sum = 0
                var count = 0
                for (r in maxOf(row - 2, 0)..minOf(row + 2, height - 1)) {
                    for (c in maxOf(column - 2, 0)..minOf(column + 2, width - 1)) {
                        val value = from[r * width + c].toInt() and 0xFFFF
                        if (abs(value - own) <= limit) {
                            sum += value
                            count++
                        }
                    }
                }
                val strength = 1f - w.toFloat() / enough
                into[at] = (own + strength * (sum / count - own)).toInt().toShort()
            }
        }
        return into
    }

    internal companion object {
        const val BLOCK = 8

        /** Colour values along a block. */
        const val CELLS = BLOCK / 2
        const val WEIGHT = 16

        /** One less, so that all weights together still fit into 8 bits. */
        const val BASE_WEIGHT = 15
        const val MOST = 16

        /** Times the noise of one pixel, the spread that noise alone gives to 16 averages of four pixels. */
        const val NOISE_SPREAD = 1.8f

        /** Up to this many times the usual difference a block counts fully, and from the second number on not at all. */
        const val FULL = 2f
        const val NONE = 4.5f

        /** Blocks this doubtful also take their neighbours out. */
        const val RIM = 0.05f

        /** The share of the usual difference that is left in the average of nine blocks, with some margin. */
        const val AROUND = 0.5f
        const val MISALIGNED = 0.08f

        /** Colour is usually less noisy than brightness by this factor. */
        const val COLOUR_NOISE = 0.6f
        const val COLOUR_ROUNDING = 0.5f

        /** What the averages of two blocks may differ by. Noise covers several values, so averaging helps less. */
        const val SPREAD = 0.7f

        /** For the average of a block. In the dark it is far stronger than brightness lets expect. */
        const val MOST_COLOUR_NOISE = 6f

        const val BIN = 32
        const val SAMPLES = 4_096
        const val CALM_CONTRAST = 24
        const val SMEARED = 4f
        const val FEWEST_TO_SMOOTH = 4

        /** From 1 for a difference like the usual one to 0 for one that noise cannot explain. */
        fun calm(excess: Float): Float {
            // Blocks beyond the picture have no number and fail every comparison.
            return if (excess < NONE) ((NONE - excess) / (NONE - FULL)).coerceIn(0f, 1f) else 0f
        }
    }
}

/** What one shot shows in each block: how far it is moved, how much it differs from the base, and how far it counts. */
internal class Blocks(size: Int) {
    val dx = ShortArray(size)
    val dy = ShortArray(size)
    val difference = FloatArray(size)
    val differenceU = FloatArray(size)
    val differenceV = FloatArray(size)
    val trust = FloatArray(size)
    val calm = FloatArray(size)
}

/** What still blocks of a shot usually differ by at each brightness, and what is allowed for a block with this contrast. */
internal class Usual(private val y: FloatArray, private val u: FloatArray, private val v: FloatArray) {
    fun y(bin: Int, contrast: Int) = with(y[bin], misaligned(contrast))

    /** [spread] is how much the colours within the block differ. */
    fun u(bin: Int, contrast: Int, spread: Float) = with(u[bin], misaligned(contrast) + Merger.COLOUR_ROUNDING + Merger.SPREAD * spread)
    fun v(bin: Int, contrast: Int, spread: Float) = with(v[bin], misaligned(contrast) + Merger.COLOUR_ROUNDING + Merger.SPREAD * spread)

    /** Half a pixel of misalignment shows where the picture has structure. */
    private fun misaligned(contrast: Int) = Merger.MISALIGNED * contrast
    private fun with(usual: Float, structure: Float) = sqrt(usual * usual + structure * structure)
}
