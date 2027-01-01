// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.core.imaging

/**
 * Joins a [piece] to a [canvas] that it overlaps, at its right if [direction] is 1 and at its left if it is -1.
 *
 * Both are cut along a seam. At the seam the piece is bent by what the pictures are still apart there, and less and
 * less towards the end of the overlap. Their difference in brightness and colour is spread over the whole overlap: the
 * canvas takes on more and more of it up to the seam, and the piece less and less of the rest from there on.
 */
internal class Joiner private constructor(
    private val canvas: Canvas,
    private val piece: Piece,
    private val direction: Int,
    private val pixelsPerRadian: Float,
    /** Where the piece is known with a few pixels around, which bending needs. */
    private val usable: Spans,
    /** What both show, in columns of the cylinder. */
    private val area: Area,
) {
    private lateinit var seam: Seam

    /** Decides everything, and leaves the canvas alone. */
    suspend fun prepare() {
        seam = SeamPlanner(canvas, piece, area, pixelsPerRadian).plan()
    }

    /** Changes the canvas. */
    suspend fun draw() {
        val before = Spans(canvas.spans.top.copyOf(), canvas.spans.bottom.copyOf())
        val from = maxOf(canvas.left, piece.left)
        val to = minOf(canvas.left + canvas.width, piece.left + piece.luma.width)
        inRows(canvas.height / 2) { part ->
            for (row in part) {
                drawLuma(row * 2, from, to, before)
                drawLuma(row * 2 + 1, from, to, before)
                drawColour(row, from, to, before)
            }
        }
        inRows(to - from) { part -> for (column in part) extend(from + column, before) }
    }

    /** The part of the piece: 0 before the seam, 1 behind it, as seen in the direction of the turn. */
    private fun part(x: Float, cut: Int) = (direction * (x - cut) / CROSSING + 0.5f).coerceIn(0f, 1f)

    /** From 0 where the overlap begins to 1 where it ends. */
    private fun ramp(x: Float) =
        (if (direction > 0) (x - area.left) / area.width else (area.right - x) / area.width).coerceIn(0f, 1f)

    /** How far the piece is bent: fully up to the seam, not at all from the end of the overlap on. */
    private fun bend(x: Float, cut: Int) = if (direction > 0) {
        ((area.right - x) / (area.right - cut)).coerceIn(0f, 1f)
    } else {
        ((x - area.left) / (cut - area.left)).coerceIn(0f, 1f)
    }

    private fun isUsable(x: Float, y: Float): Boolean {
        if (x < -0.5f || y < -0.5f) return false
        val column = (x + 0.5f).toInt()
        val row = (y + 0.5f).toInt()
        return column < usable.size && row >= usable.top[column] && row < usable.bottom[column]
    }

    private fun drawLuma(y: Int, from: Int, to: Int, before: Spans) {
        val at = seam.at(y)
        val cut = seam.columns[at]
        val start = y * canvas.width - canvas.left
        val luma = canvas.luma
        val gain = seam.gain[at]
        val dx = seam.dx[at]
        val dy = seam.dy[at]
        for (column in from until to) {
            val x = column + 0.5f
            val c = column - canvas.left
            val isOld = y >= before.top[c] && y < before.bottom[c]
            var part = part(x, cut)
            // Both sides meet at the seam, whatever the ramp says there.
            val change = 1 + ramp(x) * (gain - 1)
            if (isOld && part == 0f) {
                // Most of the overlap: there it does not matter what the piece shows.
                if (change != 1f) luma[start + column] = ((luma[start + column].toInt() and 0xFF) * change).rounded()
                continue
            }
            val bend = bend(x, cut)
            val pieceX = column - piece.left + dx * bend
            val pieceY = y + dy * bend
            val isNew = isUsable(pieceX, pieceY)
            if (!isOld && !isNew) continue
            if (!isOld) part = 1f else if (!isNew) part = 0f
            if (part == 0f && change == 1f) continue
            var value = 0f
            if (part < 1) value += (1 - part) * (luma[start + column].toInt() and 0xFF) * change
            if (part > 0) {
                val own = if (bend == 0f) {
                    (piece.luma.data[y * piece.luma.width + column - piece.left].toInt() and 0xFF).toFloat()
                } else {
                    piece.luma.sharp(pieceX, pieceY)
                }
                value += part * own * change / gain
            }
            luma[start + column] = value.rounded()
        }
    }

    private fun drawColour(row: Int, from: Int, to: Int, before: Spans) {
        val y = row * 2
        val at = seam.at(y)
        val cut = seam.columns[at]
        val start = row * (canvas.width / 2) - canvas.left / 2
        val dx = seam.dx[at]
        val dy = seam.dy[at]
        val moreU = seam.moreU[at]
        val moreV = seam.moreV[at]
        for (column in from until to step 2) {
            val x = column + 1f
            val c = column - canvas.left
            val isOld = y + 1 >= minOf(before.top[c], before.top[c + 1]) && y < maxOf(before.bottom[c], before.bottom[c + 1])
            var part = part(x, cut)
            val ramp = ramp(x)
            val i = start + column / 2
            if (isOld && part == 0f) {
                canvas.u[i] = ((canvas.u[i].toInt() and 0xFF) + ramp * moreU).rounded()
                canvas.v[i] = ((canvas.v[i].toInt() and 0xFF) + ramp * moreV).rounded()
                continue
            }
            val bend = bend(x, cut)
            val pieceX = column - piece.left + dx * bend
            val pieceY = y + dy * bend
            val isNew = isUsable(pieceX, pieceY) || isUsable(pieceX + 1, pieceY + 1)
            if (!isOld && !isNew) continue
            if (!isOld) part = 1f else if (!isNew) part = 0f
            canvas.u[i] = mixed(canvas.u[i], piece.u, pieceX, pieceY, part, ramp, moreU)
            canvas.v[i] = mixed(canvas.v[i], piece.v, pieceX, pieceY, part, ramp, moreV)
        }
    }

    private fun mixed(old: Byte, new: ByteArray, x: Float, y: Float, part: Float, ramp: Float, more: Float): Byte {
        var value = 0f
        if (part < 1) value += (1 - part) * ((old.toInt() and 0xFF) + ramp * more)
        if (part > 0) value += part * (new.between(x / 2, y / 2, piece.luma.width / 2, piece.luma.height / 2) - (1 - ramp) * more)
        return value.rounded()
    }

    /** Adds what the piece has drawn in a column to what is known. */
    private fun extend(column: Int, before: Spans) {
        fun isNew(y: Int): Boolean {
            val at = seam.at(y)
            val bend = bend(column + 0.5f, seam.columns[at])
            return isUsable(column - piece.left + seam.dx[at] * bend, y + seam.dy[at] * bend)
        }
        var top = 0
        while (top < canvas.height && !isNew(top)) top++
        if (top == canvas.height) return
        var bottom = canvas.height
        while (!isNew(bottom - 1)) bottom--
        val c = column - canvas.left
        val isApart = top > before.bottom[c] || bottom < before.top[c]
        if (isApart && bottom - top < before.bottom[c] - before.top[c]) return
        canvas.spans.top[c] = if (isApart) top else minOf(top, before.top[c])
        canvas.spans.bottom[c] = if (isApart) bottom else maxOf(bottom, before.bottom[c])
    }

    companion object {
        private const val BORDER = 2

        /** Details change over within this many pixels. */
        private const val CROSSING = 4f

        /** A seam needs an area at least this wide and high. */
        private const val LEAST = 32

        /** Null if the two have too little in common for a seam. */
        fun of(canvas: Canvas, piece: Piece, direction: Int, pixelsPerRadian: Float): Joiner? {
            val usable = Spans.of(piece.known, piece.luma.width, piece.luma.height).without(BORDER)
            val from = maxOf(canvas.left, piece.left)
            val to = minOf(canvas.left + canvas.width, piece.left + piece.luma.width)
            if (from >= to) return null
            val both = canvas.spans.shared(usable, piece.left - canvas.left, from - canvas.left until to - canvas.left)
            val area = both.largestArea() ?: return null
            if (area.width < LEAST || area.height < LEAST) return null
            val place = Area(from + area.left, area.top, from + area.right, area.bottom)
            return Joiner(canvas, piece, direction, pixelsPerRadian, usable, place)
        }
    }
}
