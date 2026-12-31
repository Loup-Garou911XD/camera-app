// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.core.imaging

/** An upright rectangle. [right] and [bottom] are just outside of it. */
internal class Area(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val width get() = right - left
    val height get() = bottom - top
}

/**
 * Which rows of each column are known: from [top] until [bottom]. A photo on a cylinder has no gaps within a column.
 * Where nothing is known, the top is not above the bottom.
 */
internal class Spans(val top: IntArray, val bottom: IntArray) {
    constructor(size: Int) : this(IntArray(size) { NOWHERE }, IntArray(size) { -NOWHERE })

    val size get() = top.size

    /** The first column where something is known, or [size]. */
    fun first(): Int {
        var x = 0
        while (x < size && top[x] >= bottom[x]) x++
        return x
    }

    /** The column after the last one where something is known, or 0. */
    fun end(): Int {
        var x = size
        while (x > 0 && top[x - 1] >= bottom[x - 1]) x--
        return x
    }

    /** Leaves out [by] pixels along the whole border, also where it is slanted. */
    fun without(by: Int): Spans {
        val less = Spans(size)
        for (x in by until size - by) {
            less.top[x] = (x - by..x + by).maxOf { top[it] } + by
            less.bottom[x] = (x - by..x + by).minOf { bottom[it] } - by
        }
        return less
    }

    /** What is known here and in [other] as well, whose column 0 is column [offset] here, for [columns] of this one. */
    fun shared(other: Spans, offset: Int, columns: IntRange): Spans {
        val both = Spans(columns.count())
        for (x in columns) {
            both.top[x - columns.first] = maxOf(top[x], other.top[x - offset])
            both.bottom[x - columns.first] = minOf(bottom[x], other.bottom[x - offset])
        }
        return both
    }

    /** The largest area in which everything is known, with even borders, or null if there is none. */
    fun largestArea(): Area? {
        val pairs = size / 2
        val tops = IntArray(pairs) { x -> maxOf(top[x * 2], top[x * 2 + 1]).let { it + (it and 1) } }
        val bottoms = IntArray(pairs) { x -> minOf(bottom[x * 2], bottom[x * 2 + 1]).let { it - (it and 1) } }
        var most = 0L
        var area: Area? = null
        for (left in 0 until pairs) {
            var highest = tops[left]
            var lowest = bottoms[left]
            var right = left
            // Stops when even all the columns that are left could not make it larger.
            while (right < pairs && (lowest - highest).toLong() * (pairs - left) > most) {
                highest = maxOf(highest, tops[right])
                lowest = minOf(lowest, bottoms[right])
                right++
                val size = (lowest - highest).toLong() * (right - left)
                if (lowest > highest && size > most) {
                    most = size
                    area = Area(left * 2, highest, right * 2, lowest)
                }
            }
        }
        return area
    }

    companion object {
        /** Far outside of every picture, but not so far that a few pixels more would overflow. */
        private const val NOWHERE = 1 shl 28

        /** From one value for each pixel that is 0 where nothing is known. */
        fun of(known: ByteArray, width: Int, height: Int): Spans {
            val spans = Spans(width)
            for (x in 0 until width) {
                var top = 0
                while (top < height && known[top * width + x].toInt() == 0) top++
                if (top == height) continue
                var bottom = height
                while (known[(bottom - 1) * width + x].toInt() == 0) bottom--
                spans.top[x] = top
                spans.bottom[x] = bottom
            }
            return spans
        }
    }
}

/**
 * The part of a cylinder that a panorama is drawn on. Its first column is column [left] of the cylinder, and that and
 * the size are even. Colour has half the size, as in a [Piece]. [spans] says what has been drawn so far.
 */
internal class Canvas(
    val left: Int,
    val width: Int,
    val height: Int,
    val luma: ByteArray,
    val u: ByteArray,
    val v: ByteArray,
    val spans: Spans,
) {
    constructor(piece: Piece) : this(
        piece.left, piece.luma.width, piece.luma.height, piece.luma.data, piece.u, piece.v,
        Spans.of(piece.known, piece.luma.width, piece.luma.height),
    )

    /** Of the cylinder: the first column that is known, and the one after the last. */
    val from get() = left + spans.first()
    val to get() = left + spans.end()

    /** Copies this to another place on a larger or smaller canvas. What does not fit is cut off. */
    fun onto(left: Int, width: Int): Canvas {
        val into = Canvas(
            left, width, height,
            ByteArray(width * height), ByteArray(width / 2 * (height / 2)), ByteArray(width / 2 * (height / 2)), Spans(width),
        )
        val from = maxOf(left, this.left)
        val to = minOf(left + width, this.left + this.width)
        if (from >= to) return into
        for (y in 0 until height) {
            System.arraycopy(luma, y * this.width + from - this.left, into.luma, y * width + from - left, to - from)
        }
        for (y in 0 until height / 2) {
            val at = y * (this.width / 2) + (from - this.left) / 2
            val there = y * (width / 2) + (from - left) / 2
            System.arraycopy(u, at, into.u, there, (to - from) / 2)
            System.arraycopy(v, at, into.v, there, (to - from) / 2)
        }
        System.arraycopy(spans.top, from - this.left, into.spans.top, from - left, to - from)
        System.arraycopy(spans.bottom, from - this.left, into.spans.bottom, from - left, to - from)
        return into
    }
}
