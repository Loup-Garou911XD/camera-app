// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.core.imaging

/** The movement at a place between the points. */
internal fun TileShifts.between(values: FloatArray, x: Float, y: Float): Float {
    val column = (x / tile).toInt().coerceIn(0, columns - 2)
    val row = (y / tile).toInt().coerceIn(0, rows - 2)
    val fx = (x / tile - column).coerceIn(0f, 1f)
    val fy = (y / tile - row).coerceIn(0f, 1f)
    val at = row * columns + column
    val top = values[at] * (1 - fx) + values[at + 1] * fx
    val bottom = values[at + columns] * (1 - fx) + values[at + columns + 1] * fx
    return top * (1 - fy) + bottom * fy
}

internal fun Float.rounded() = (this + 0.5f).toInt().coerceIn(0, 255).toByte()

/** The value between the four pixels around a place, or at the border next to it. */
internal fun ByteArray.between(x: Float, y: Float, width: Int, height: Int): Float {
    val column = x.coerceIn(0f, width - 1.001f)
    val row = y.coerceIn(0f, height - 1.001f)
    val left = column.toInt()
    val top = row.toInt()
    val fx = column - left
    val fy = row - top
    val at = top * width + left
    val upper = (this[at].toInt() and 0xFF) * (1 - fx) + (this[at + 1].toInt() and 0xFF) * fx
    val lower = (this[at + width].toInt() and 0xFF) * (1 - fx) + (this[at + width + 1].toInt() and 0xFF) * fx
    return upper * (1 - fy) + lower * fy
}

/** The whole number below. On some processors the usual function takes longer than everything else for a pixel. */
private fun Float.down(): Int {
    val cut = toInt()
    return if (cut > this) cut - 1 else cut
}

/** Like [between], but by a curve through four pixels in each direction, which keeps details sharper. */
internal fun Luma.sharp(x: Float, y: Float): Float {
    val left = x.down()
    val top = y.down()
    val across = ((x - left) * PHASES + 0.5f).toInt() * 4
    val down = ((y - top) * PHASES + 0.5f).toInt() * 4
    val l = left.coerceIn(1, width - 3)
    val t = top.coerceIn(1, height - 3)
    // Everything is read only once, since this runs for millions of pixels.
    val from = data
    val curve = CURVE
    val a = curve[across]
    val b = curve[across + 1]
    val c = curve[across + 2]
    val d = curve[across + 3]
    var i = (t - 1) * width + l - 1
    var sum = 0f
    for (row in 0 until 4) {
        sum += curve[down + row] * (
            a * (from[i].toInt() and 0xFF) + b * (from[i + 1].toInt() and 0xFF) +
                c * (from[i + 2].toInt() and 0xFF) + d * (from[i + 3].toInt() and 0xFF)
            )
        i += width
    }
    return sum
}

/** Steps between two pixels, and for each the weights of the four around. */
private const val PHASES = 64
private val CURVE = FloatArray((PHASES + 1) * 4) { i ->
    val t = i / 4 / PHASES.toFloat()
    when (i % 4) {
        0 -> ((2 - t) * t - 1) * t / 2
        1 -> ((3 * t - 5) * t * t + 2) / 2
        2 -> ((4 - 3 * t) * t + 1) * t / 2
        else -> (t - 1) * t * t / 2
    }
}
