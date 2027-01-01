// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.core.imaging

import kotlin.math.roundToInt

/**
 * Columns in which somebody may be walking. In front of sky or a plain wall a walker is nearly all that can be
 * recognised, but fills only a few columns. So what is left without them tells whether it is the same place.
 */
internal object Crowd {
    /** How many columns in a row somebody may fill who was seen twice, in degrees and as a share of all. */
    private const val WIDE = 24.0
    private const val MOST = 0.6

    /** How many pixels at each side still show a part of somebody. */
    private const val ASIDE = 8

    /** How many pixels at each side tell how bright it is there. */
    private const val SIDE = 4

    /** The columns next to each other that have the highest [values]. Each is [tile] pixels wide. */
    fun highest(values: FloatArray, tile: Int, pixelsPerRadian: Float): IntRange {
        val wide = minOf((Math.toRadians(WIDE) * pixelsPerRadian / tile).roundToInt(), (values.size * MOST).toInt())
        val from = (0..values.size - wide).maxBy { first -> (first until first + wide).sumOf { values[it].toDouble() } }
        return from until from + wide
    }

    /** The pixels from left to right among which two pictures of the same size show most upright edges. */
    fun busiest(a: Pyramid, b: Pyramid, pixelsPerRadian: Float): IntRange {
        val tile = Doubt.TILE
        val edges = FloatArray(a.levels[0].width / tile)
        for (luma in listOf(a.levels[1], b.levels[1])) {
            for (y in 0 until luma.height) for (x in 1 until minOf(luma.width - 1, edges.size * tile / 2)) {
                val i = y * luma.width + x
                val slope = (luma.data[i + 1].toInt() and 0xFF) - (luma.data[i - 1].toInt() and 0xFF)
                edges[x * 2 / tile] += (slope * slope).toFloat()
            }
        }
        val highest = highest(edges, tile, pixelsPerRadian)
        return highest.first * tile - ASIDE..(highest.last + 1) * tile + ASIDE
    }

    /** The same picture with nothing to recognise in [columns]: each row goes evenly from one side to the other. */
    fun without(columns: IntRange, luma: Luma): Luma {
        val from = maxOf(columns.first, 0)
        val to = minOf(columns.last, luma.width - 1)
        val data = luma.data.copyOf()
        val isOpenLeft = from >= SIDE
        val isOpenRight = to < luma.width - SIDE
        for (y in 0 until luma.height) {
            val row = y * luma.width
            fun side(x: Int) = (x until x + SIDE).sumOf { luma.data[row + it].toInt() and 0xFF } / SIDE.toFloat()
            val right = if (isOpenRight) side(to + 1) else 0f
            val left = if (isOpenLeft) side(from - SIDE) else right
            val step = ((if (isOpenRight) right else left) - left) / (to - from + 2)
            for (x in from..to) data[row + x] = (left + step * (x - from + 1)).roundToInt().toByte()
        }
        return Luma(luma.width, luma.height, data)
    }
}
