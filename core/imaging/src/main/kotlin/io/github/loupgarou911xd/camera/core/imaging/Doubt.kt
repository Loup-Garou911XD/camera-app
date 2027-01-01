// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.core.imaging

/**
 * How much of a picture shows something else than another one of the same size, from 0 to 1. Unlike [Mismatch], it does
 * not ask for the last bit: where an edge is a pixel aside, that explains a large difference. So bright lines that
 * meet by chance prove little, and the calm areas between them tell whether it is really the same place.
 */
internal object Doubt {
    /** How wide and high a square is, in pixels. */
    const val TILE = 16

    /** Beyond this, squared and in usual differences, a pixel shows something else, and how much does not matter. */
    private const val MOST = 9f

    /** Drawing on the cylinder hides some of the noise from the estimate, and the difference has that of both. */
    private const val HIDDEN = 4f
    private const val LEAST = 0.5f

    suspend fun of(a: Luma, b: Luma, noise: NoiseModel): Float {
        val columns = columns(a, b, noise)
        return if (columns.isEmpty()) 0f else columns.average().toFloat()
    }

    /** The same for each column of squares. */
    suspend fun columns(a: Luma, b: Luma, noise: NoiseModel): FloatArray {
        val columns = a.width / TILE
        val rows = a.height / TILE
        if (rows == 0) return FloatArray(0)
        val tiles = FloatArray(columns * rows)
        inRows(rows) { part ->
            for (row in part) for (column in 0 until columns) {
                tiles[row * columns + column] = tile(a, b, noise, column * TILE, row * TILE)
            }
        }
        return FloatArray(columns) { column ->
            (0 until rows).sumOf { tiles[it * columns + column].toDouble() }.toFloat() / (rows * TILE * TILE)
        }
    }

    private fun tile(a: Luma, b: Luma, noise: NoiseModel, left: Int, top: Int): Float {
        val width = a.width
        val first = a.data
        val second = b.data
        var level = 0
        var other = 0
        for (y in top until top + TILE) for (i in y * width + left until y * width + left + TILE) {
            level += first[i].toInt() and 0xFF
            other += second[i].toInt() and 0xFF
        }
        // The light may differ.
        val brighter = (level + 1f) / (other + 1f)
        val usual = noise.at(level / (TILE * TILE)).let { HIDDEN * it * it } + LEAST
        var sum = 0f
        for (y in maxOf(top, 1) until minOf(top + TILE, a.height - 1)) {
            for (i in y * width + maxOf(left, 1) until y * width + minOf(left + TILE, width - 1)) {
                val steep = maxOf(slope(first, i, width), slope(second, i, width)) / 4f
                val apart = (first[i].toInt() and 0xFF) - (second[i].toInt() and 0xFF) * brighter
                sum += minOf(apart * apart / (usual + steep), MOST)
            }
        }
        return sum / MOST
    }

    /** Four times the square of how much the brightness changes from pixel to pixel. */
    private fun slope(data: ByteArray, i: Int, width: Int): Int {
        val across = (data[i + 1].toInt() and 0xFF) - (data[i - 1].toInt() and 0xFF)
        val down = (data[i + width].toInt() and 0xFF) - (data[i - width].toInt() and 0xFF)
        return across * across + down * down
    }
}
