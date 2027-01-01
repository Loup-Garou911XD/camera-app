// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.core.imaging

import kotlin.math.abs
import kotlin.math.sign
import kotlin.math.sqrt

/**
 * A second group of shots for each block in dispute, with the sums of their values. Memory is taken in portions, only
 * when needed, and for at most [most] of all [blocks]. Blocks beyond that have no group.
 */
internal class Rivals(
    blocks: Int,
    private val most: Int,
    private val memory: (Int) -> ShortArray = ::ShortArray,
    private val spareMemory: (Int) -> ShortArray = ::ShortArray,
) {
    class Portion(size: Int, memory: (Int) -> ShortArray) {
        /** For each block its brightness, then both colours. 16 bits hold more shots than can be added. */
        val sums = memory(size * VALUES)

        /** One bit for each shot in the sums. */
        val members = ShortArray(size)
        val votes = ByteArray(size)

        /** How many more shots were added to the sums than did not fit them or what is next to them. */
        val purity = ByteArray(size)

        /** One bit for each shot that differed from the base, and its averages, to count at the end who looks like the group. */
        val seen = ShortArray(size)
        val looks = ByteArray(size * SHOTS * CHANNELS)

        /** The sum of what the averages of its shots differ from the base by. */
        val difference = FloatArray(size)
        val differenceU = FloatArray(size)
        val differenceV = FloatArray(size)

        /** As for blocks of the base, from the first shot of the group. */
        val contrast = ByteArray(size)
        val spreadU = FloatArray(size)
        val spreadV = FloatArray(size)

        /** How well the current shot fits the group, from 0 to 1, without a look at its neighbours. */
        val fit = FloatArray(size)
    }

    private val portions = arrayOfNulls<Portion>((most + PORTION - 1) / PORTION)
    private val places = IntArray(blocks) { NO_GROUP }
    var taken = 0
        private set
    private var isFull = false

    @Volatile
    private var spare: ShortArray? = null

    /** Where the group of a block is, or [NO_GROUP]. */
    fun place(block: Int) = places[block]
    fun portion(place: Int) = portions[place / PORTION]!!
    fun members(place: Int) = portion(place).members[place % PORTION].toInt() and 0xFFFF

    /** Gives a block an empty group, or false if there is no room. Not to be called from several threads. */
    fun make(block: Int): Boolean {
        if (isFull || taken == most) return false
        if (taken % PORTION == 0) {
            addPortion()
            if (isFull) return false
        }
        places[block] = taken++
        return true
    }

    /** Only if enough is left afterwards for the rest of the merge, which would be lost without it. */
    private fun addPortion() {
        try {
            spare = spareMemory(SPARE)
            portions[taken / PORTION] = Portion(minOf(PORTION, most - taken), memory)
            // Read again, so that no compiler takes the spare for unused and leaves it out.
            isFull = spare == null
        } catch (_: OutOfMemoryError) {
            isFull = true
        } finally {
            spare = null
        }
    }

    /** Gives the place of one block to another, which starts anew. */
    fun handOver(from: Int, to: Int) {
        val place = places[from]
        places[from] = NO_GROUP
        places[to] = place
        portion(place).votes[place % PORTION] = 0
        portion(place).seen[place % PORTION] = 0
    }

    companion object {
        const val NO_GROUP = -1
        const val LUMA = 64
        const val COLOUR = 16
        const val VALUES = LUMA + 2 * COLOUR
        const val PORTION = 2_048

        /** 4 MB. */
        const val SPARE = 2_000_000

        /** As many as can be added to a base. */
        const val SHOTS = Merger.MOST - 1
        const val CHANNELS = 3

        /** Fits into 8 bits. Small differences are kept finely, large ones are off by up to two levels. */
        fun packed(difference: Float) = Math.round(sqrt(abs(difference)) * FINE * sign(difference)).coerceIn(-127, 127).toByte()
        fun unpacked(look: Byte) = (look / FINE).let { it * abs(it) }

        /** How far an unpacked difference can be off: half a step of its root. */
        fun rounding(unpacked: Float) = (sqrt(abs(unpacked)) + 0.25f / FINE) / FINE
        private const val FINE = 7.9f
    }
}

/**
 * Lets most shots decide what each block shows. Shots that do not fit the base form a group of their own. One that
 * fits neither takes a vote from the group, and replaces it when none is left. So the background is found even if the
 * first shots that differ from the base differ from each other. How many shots look like the group is counted at the
 * end, because those before it was replaced count as well.
 */
internal class Majority(
    private val width: Int,
    private val height: Int,
    private val brightness: ByteArray,
    private val noise: NoiseModel,
    memory: (Int) -> ShortArray,
) {
    private val half = width / 2
    private val halfHeight = height / 2
    private val columns = (width + BLOCK - 1) / BLOCK
    private val rows = (height + BLOCK - 1) / BLOCK

    /** How many blocks have a second group. */
    val disputed get() = rivals.taken
    private val rivals = Rivals(columns * rows, columns * rows / 4, memory)

    /** How many shots fit the base, which counts as well. */
    private val agreeing = ByteArray(columns * rows) { 1 }

    /** What the current shot is to each block. In the end, whether its group is shown. */
    private val stance = ByteArray(columns * rows)
    private val usual = arrayOfNulls<Usual>(Merger.MOST)

    /** A shot after it was judged against the base. [number] starts at 1. */
    class Shot(val number: Int, val y: ByteArray, val u: ByteArray, val v: ByteArray, val blocks: Blocks, val usual: Usual)

    suspend fun add(shot: Shot) {
        val disputes = IntArray(rows)
        inRows(rows) { part -> for (row in part) disputes[row] = compareWithBase(shot.blocks, row) }
        // In other light or knocked. Or the base is, and then no part of the picture should follow the others.
        if (disputes.sum() > stance.size / 4) return
        usual[shot.number] = shot.usual
        inRows(rows) { part ->
            for (i in part.first * columns until (part.last + 1) * columns) if (stance[i] == FITS) agreeing[i]++
        }
        if (disputes.all { it == 0 }) return
        inRows(rows) { part -> for (row in part) for (column in 0 until columns) fit(shot, row * columns + column) }
        inRows(rows) { part ->
            for (row in part) if (disputes[row] > 0) for (column in 0 until columns) {
                val i = row * columns + column
                if (stance[i] == DIFFERS && isLikeGroup(i)) stance[i] = if (isQuietBeside(shot, column, row)) JOINS else RESEMBLES
            }
        }
        makeRoom()
        inRows(rows) { part -> for (row in part) if (disputes[row] > 0) for (column in 0 until columns) vote(shot, column, row) }
    }

    /** One block after the other, so that the same ones get the last places each time. */
    private fun makeRoom() {
        var lost = 0
        for (i in stance.indices) {
            if (stance[i] != DIFFERS || rivals.place(i) != Rivals.NO_GROUP || rivals.make(i)) continue
            while (lost < stance.size && !hasLost(lost)) lost++
            if (lost == stance.size) return
            rivals.handOver(lost, i)
        }
    }

    /** True where a passing difference is over: this shot fits the base again, as most did. */
    private fun hasLost(i: Int): Boolean {
        val place = rivals.place(i)
        return stance[i] == FITS && place != Rivals.NO_GROUP && rivals.portion(place).votes[place % Rivals.PORTION] < agreeing[i]
    }

    /** In how many blocks of the row the shot differs from the base. */
    private fun compareWithBase(blocks: Blocks, row: Int): Int {
        var disputes = 0
        for (column in 0 until columns) {
            val i = row * columns + column
            stance[i] = when {
                blocks.trust[i] >= ENOUGH -> FITS
                isUnknown(blocks, column, row) -> ABSENT
                blocks.calm[i] >= ENOUGH && isQuietAround(blocks, column, row) -> FITS
                else -> DIFFERS
            }
            if (stance[i] == DIFFERS) disputes++
        }
        return disputes
    }

    /**
     * Beyond the picture, a shot says nothing about a block. Nor does it about the blocks next to those, which are
     * judged by what is around them. Neither speaks against its neighbours.
     */
    private fun isUnknown(blocks: Blocks, column: Int, row: Int): Boolean {
        for (r in maxOf(row - 1, 0)..minOf(row + 1, rows - 1)) {
            for (c in maxOf(column - 1, 0)..minOf(column + 1, columns - 1)) if (blocks.difference[r * columns + c].isNaN()) return true
        }
        return false
    }

    private fun isQuietAround(blocks: Blocks, column: Int, row: Int): Boolean {
        for (r in maxOf(row - 1, 0)..minOf(row + 1, rows - 1)) for (c in maxOf(column - 1, 0)..minOf(column + 1, columns - 1)) {
            if (blocks.calm[r * columns + c] < Merger.RIM && !isUnknown(blocks, c, r)) return false
        }
        return true
    }

    private fun fit(shot: Shot, i: Int) {
        val place = rivals.place(i)
        if (place == Rivals.NO_GROUP) return
        val portion = rivals.portion(place)
        val at = place % Rivals.PORTION
        val blocks = shot.blocks
        portion.fit[at] = fit(i, shot.usual, blocks.difference[i], blocks.differenceU[i], blocks.differenceV[i])
    }

    /** How well averages that differ from the base by this much fit the group of a block. */
    private fun fit(
        i: Int,
        usual: Usual,
        difference: Float,
        differenceU: Float,
        differenceV: Float,
        isPacked: Boolean = false,
    ): Float {
        val place = rivals.place(i)
        val portion = rivals.portion(place)
        val at = place % Rivals.PORTION
        val count = rivals.members(place).countOneBits()
        val bin = bin(i)
        fun rounding(unpacked: Float) = if (isPacked) Rivals.rounding(unpacked) else 0f
        val excess = maxOf(
            beyond(difference - portion.difference[at] / count, rounding(difference)) / usual.ofY(bin, portion, at),
            beyond(differenceU - portion.differenceU[at] / count, rounding(differenceU)) / usual.ofU(bin, portion, at),
            beyond(differenceV - portion.differenceV[at] / count, rounding(differenceV)) / usual.ofV(bin, portion, at),
        )
        return Merger.calm(excess)
    }

    private fun beyond(apart: Float, rounding: Float) = maxOf(abs(apart) - rounding, 0f)

    private fun isLikeGroup(i: Int): Boolean {
        val place = rivals.place(i)
        return place != Rivals.NO_GROUP && rivals.portion(place).fit[place % Rivals.PORTION] >= ENOUGH
    }

    /** As bright as the group, which can be far from the base. */
    private fun bin(i: Int): Int {
        val place = rivals.place(i)
        val off = rivals.portion(place).difference[place % Rivals.PORTION] / rivals.members(place).countOneBits()
        return ((brightness[i].toInt() and 0xFF) + off).toInt().coerceIn(0, 255) / Merger.BIN
    }

    private fun Usual.ofY(bin: Int, portion: Rivals.Portion, at: Int) =
        y(bin, portion.contrast[at].toInt() and 0xFF)

    private fun Usual.ofU(bin: Int, portion: Rivals.Portion, at: Int) =
        u(bin, portion.contrast[at].toInt() and 0xFF, portion.spreadU[at])

    private fun Usual.ofV(bin: Int, portion: Rivals.Portion, at: Int) =
        v(bin, portion.contrast[at].toInt() and 0xFF, portion.spreadV[at])

    /** For a block that looks like its group. As with the base, something next to it may reach into it with a few pixels. */
    private fun isQuietBeside(shot: Shot, column: Int, row: Int): Boolean {
        val own = rivals.place(row * columns + column)
        val blocks = shot.blocks
        var sum = 0f
        var sumU = 0f
        var sumV = 0f
        var count = 0
        for (r in maxOf(row - 1, 0)..minOf(row + 1, rows - 1)) for (c in maxOf(column - 1, 0)..minOf(column + 1, columns - 1)) {
            val i = r * columns + c
            if (isUnknown(blocks, c, r)) continue
            val place = rivals.place(i)
            var calm = blocks.calm[i]
            var isGroup = false
            if (place != Rivals.NO_GROUP) {
                val fit = rivals.portion(place).fit[place % Rivals.PORTION]
                // Shots of this group that are in the one next door too tell what belongs beside it. If there are none,
                // the shot only has to show something known there: somebody may have been there in another shot.
                isGroup = rivals.members(place) and rivals.members(own) != 0 || fit > calm
                if (isGroup) calm = fit
            }
            if (calm < Merger.RIM) return false
            val portion = if (isGroup) rivals.portion(place) else null
            val at = place % Rivals.PORTION
            val shots = if (isGroup) rivals.members(place).countOneBits() else 1
            sum += blocks.difference[i] - (portion?.difference?.get(at) ?: 0f) / shots
            sumU += blocks.differenceU[i] - (portion?.differenceU?.get(at) ?: 0f) / shots
            sumV += blocks.differenceV[i] - (portion?.differenceV?.get(at) ?: 0f) / shots
            count++
        }
        val bin = bin(row * columns + column)
        val portion = rivals.portion(own)
        val at = own % Rivals.PORTION
        val excess = maxOf(
            abs(sum / count) / shot.usual.ofY(bin, portion, at),
            abs(sumU / count) / shot.usual.ofU(bin, portion, at),
            abs(sumV / count) / shot.usual.ofV(bin, portion, at),
        )
        return Merger.calm(excess / Merger.AROUND) >= ENOUGH
    }

    private fun vote(shot: Shot, column: Int, row: Int) {
        val i = row * columns + column
        val place = rivals.place(i)
        if (place == Rivals.NO_GROUP || stance[i] == FITS || stance[i] == ABSENT) return
        val portion = rivals.portion(place)
        val at = place % Rivals.PORTION
        remember(shot, i, portion, at)
        if (stance[i] != JOINS) portion.purity[at]--
        if (stance[i] == DIFFERS) {
            portion.votes[at]--
            if (portion.votes[at] > 0) return
            portion.votes[at] = 0
        }
        portion.votes[at]++
        // Either a shot that is turned away or the sums have a few pixels of somebody next door. What fits more often stays.
        val isNew = stance[i] == DIFFERS || portion.purity[at] <= 0
        if (stance[i] == RESEMBLES && !isNew) return
        if (isNew) {
            portion.purity[at] = 0
            portion.members[at] = 0
            portion.difference[at] = 0f
            portion.differenceU[at] = 0f
            portion.differenceV[at] = 0f
            portion.sums.fill(0, at * Rivals.VALUES, (at + 1) * Rivals.VALUES)
        }
        portion.purity[at]++
        portion.members[at] = (portion.members[at].toInt() or (1 shl shot.number)).toShort()
        portion.difference[at] += shot.blocks.difference[i]
        portion.differenceU[at] += shot.blocks.differenceU[i]
        portion.differenceV[at] += shot.blocks.differenceV[i]
        sum(shot, column, row, portion.sums, at * Rivals.VALUES)
        if (isNew) describe(portion, at)
    }

    private fun remember(shot: Shot, i: Int, portion: Rivals.Portion, at: Int) {
        val look = (at * Rivals.SHOTS + shot.number - 1) * Rivals.CHANNELS
        portion.looks[look] = Rivals.packed(shot.blocks.difference[i])
        portion.looks[look + 1] = Rivals.packed(shot.blocks.differenceU[i])
        portion.looks[look + 2] = Rivals.packed(shot.blocks.differenceV[i])
        portion.seen[at] = (portion.seen[at].toInt() or (1 shl shot.number)).toShort()
    }

    /** How many of the shots that differed from the base look like the group, whether they are in the sums or not. */
    private fun supporters(i: Int): Int {
        val place = rivals.place(i)
        val portion = rivals.portion(place)
        val at = place % Rivals.PORTION
        var count = 0
        for (number in 1..Rivals.SHOTS) {
            if (portion.seen[at].toInt() shr number and 1 == 0) continue
            val look = (at * Rivals.SHOTS + number - 1) * Rivals.CHANNELS
            val fit = fit(
                i, usual[number]!!,
                Rivals.unpacked(portion.looks[look]), Rivals.unpacked(portion.looks[look + 1]), Rivals.unpacked(portion.looks[look + 2]),
                isPacked = true,
            )
            if (fit >= ENOUGH) count++
        }
        return count
    }

    private fun sum(shot: Shot, column: Int, row: Int, into: ShortArray, start: Int) {
        val i = row * columns + column
        val dx = shot.blocks.dx[i].toInt()
        val dy = shot.blocks.dy[i].toInt()
        for (y in 0 until BLOCK) {
            val from = (row * BLOCK + y + dy).coerceIn(0, height - 1) * width
            for (x in 0 until BLOCK) {
                val at = start + y * BLOCK + x
                into[at] = (into[at] + (shot.y[from + (column * BLOCK + x + dx).coerceIn(0, width - 1)].toInt() and 0xFF)).toShort()
            }
        }
        val halfX = Math.floorDiv(dx + 1, 2)
        val halfY = Math.floorDiv(dy + 1, 2)
        for (y in 0 until CELLS) {
            val from = (row * CELLS + y + halfY).coerceIn(0, halfHeight - 1) * half
            for (x in 0 until CELLS) {
                val there = from + (column * CELLS + x + halfX).coerceIn(0, half - 1)
                val at = start + Rivals.LUMA + y * CELLS + x
                into[at] = (into[at] + (shot.u[there].toInt() and 0xFF)).toShort()
                into[at + Rivals.COLOUR] = (into[at + Rivals.COLOUR] + (shot.v[there].toInt() and 0xFF)).toShort()
            }
        }
    }

    /** The structure of the first shot of a group, like that of the base. */
    private fun describe(portion: Rivals.Portion, at: Int) {
        val sums = portion.sums
        val start = at * Rivals.VALUES
        var all = 0
        var low = 255
        var high = 0
        for (y in 0 until BLOCK step 2) for (x in 0 until BLOCK step 2) {
            val first = start + y * BLOCK + x
            val four = sums[first] + sums[first + 1] + sums[first + BLOCK] + sums[first + BLOCK + 1]
            all += four
            low = minOf(low, four / 4)
            high = maxOf(high, four / 4)
        }
        portion.contrast[at] = (high - low - Merger.NOISE_SPREAD * noise.at(all / Rivals.LUMA)).toInt().coerceIn(0, 255).toByte()
        portion.spreadU[at] = spread(sums, start + Rivals.LUMA)
        portion.spreadV[at] = spread(sums, start + Rivals.LUMA + Rivals.COLOUR)
    }

    private fun spread(sums: ShortArray, start: Int): Float {
        var sum = 0f
        var squares = 0f
        for (at in start until start + Rivals.COLOUR) {
            sum += sums[at]
            squares += sums[at].toFloat() * sums[at]
        }
        val mean = sum / Rivals.COLOUR
        return sqrt(maxOf(squares / Rivals.COLOUR - mean * mean, 0f))
    }

    /** Puts the groups that won into the sums of the merge. */
    suspend fun show(y: ShortArray, u: ShortArray, v: ShortArray, weight: ByteArray) {
        if (rivals.taken == 0) return
        inRows(rows) { part ->
            for (i in part.first * columns until (part.last + 1) * columns) {
                stance[i] = if (rivals.place(i) != Rivals.NO_GROUP && supporters(i) > agreeing[i]) WON else FITS
            }
        }
        inRows(rows) { part ->
            for (row in part) for (column in 0 until columns) {
                if (stance[row * columns + column] == WON) show(column, row, y, u, v, weight)
            }
        }
    }

    /**
     * The group counts fully at corners where all blocks were won, and not at all at others. So the change lies within
     * the blocks around what moved, which show the same with and without it apart from a few pixels.
     */
    private fun show(column: Int, row: Int, y: ShortArray, u: ShortArray, v: ShortArray, weight: ByteArray) {
        val topLeft = corner(column, row)
        val topRight = corner(column + 1, row)
        val bottomLeft = corner(column, row + 1)
        val bottomRight = corner(column + 1, row + 1)
        if (topLeft + topRight + bottomLeft + bottomRight == 0f) return
        val place = rivals.place(row * columns + column)
        val sums = rivals.portion(place).sums
        val start = place % Rivals.PORTION * Rivals.VALUES
        val full = rivals.members(place).countOneBits() * Merger.WEIGHT
        for (cy in 0 until minOf(CELLS, halfHeight - row * CELLS)) for (cx in 0 until minOf(CELLS, half - column * CELLS)) {
            val fx = (cx + 0.5f) / CELLS
            val fy = (cy + 0.5f) / CELLS
            val share = (topLeft * (1 - fx) + topRight * fx) * (1 - fy) + (bottomLeft * (1 - fx) + bottomRight * fx) * fy
            val c = (row * CELLS + cy) * half + column * CELLS + cx
            val old = weight[c].toInt() and 0xFF
            val exact = old * (1 - share) + full * share
            val new = Math.round(exact)
            // Sums for the rounded weight, so that the average stays exact.
            val keep = (1 - share) * new / exact
            val add = share * Merger.WEIGHT * new / exact
            fun mix(into: ShortArray, at: Int, sum: Short) {
                into[at] = Math.round((into[at].toInt() and 0xFFFF) * keep + sum * add).toShort()
            }
            val at = (row * CELLS + cy) * 2 * width + (column * CELLS + cx) * 2
            val from = start + cy * 2 * BLOCK + cx * 2
            mix(y, at, sums[from])
            mix(y, at + 1, sums[from + 1])
            mix(y, at + width, sums[from + BLOCK])
            mix(y, at + width + 1, sums[from + BLOCK + 1])
            val colour = start + Rivals.LUMA + cy * CELLS + cx
            mix(u, c, sums[colour])
            mix(v, c, sums[colour + Rivals.COLOUR])
            weight[c] = new.toByte()
        }
    }

    /** Of the blocks around a corner, those beyond the picture do not count. */
    private fun corner(column: Int, row: Int): Float {
        for (r in maxOf(row - 1, 0)..minOf(row, rows - 1)) for (c in maxOf(column - 1, 0)..minOf(column, columns - 1)) {
            if (stance[r * columns + c] != WON) return 0f
        }
        return 1f
    }

    private companion object {
        const val BLOCK = Merger.BLOCK
        const val CELLS = Merger.CELLS

        /** From this trust on, a shot agrees. */
        const val ENOUGH = 0.5f

        const val FITS: Byte = 0
        const val DIFFERS: Byte = 1
        const val JOINS: Byte = 2

        /** Looks like the group, but not what is next to it. */
        const val RESEMBLES: Byte = 3
        const val ABSENT: Byte = 4
        const val WON: Byte = 5
    }
}
