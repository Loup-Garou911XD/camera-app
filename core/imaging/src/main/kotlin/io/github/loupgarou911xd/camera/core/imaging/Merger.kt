// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.core.imaging

import java.nio.ByteBuffer

/**
 * Adds up aligned pictures. Around each point of the shifts, the other picture is moved as a whole, and the
 * areas of neighbouring points fade into each other, so that no seams appear. [luma] is the brightness of [base].
 */
class Merger(private val base: YuvPicture, private val luma: Luma) {
    /** 16 bits hold 16 pictures of 8 bits with weights of up to 16. */
    private class Plane(val width: Int, val height: Int) {
        val sum = ShortArray(width * height)
    }

    private val y = Plane(base.width, base.height)
    private val u = Plane(base.width / 2, base.height / 2)
    private val v = Plane(base.width / 2, base.height / 2)

    /** One weight for each colour value and the four pixels that share it. */
    private val weight = ByteArray(u.width * u.height)
    private val colour = ByteArray(u.width * u.height)
    private val line = ThreadLocal.withInitial { ByteArray(base.uvStride) }

    var shots = 0
        private set

    suspend fun start() {
        startPlane(y, luma.data)
        startPlane(u, load(base, base.u))
        startPlane(v, load(base, base.v))
        weight.fill(BASE_WEIGHT.toByte())
        shots = 1
    }

    private suspend fun startPlane(plane: Plane, from: ByteArray) = inRows(plane.height) { rows ->
        for (i in rows.first * plane.width until (rows.last + 1) * plane.width) {
            plane.sum[i] = ((from[i].toInt() and 0xFF) * BASE_WEIGHT).toShort()
        }
    }

    suspend fun add(other: YuvPicture, otherLuma: Luma, shifts: TileShifts) {
        check(shots in 1 until MOST) { "Not started, or full" }
        add(y, otherLuma.data, shifts, shrink = 1)
        add(u, load(other, other.u), shifts, shrink = 2)
        add(v, load(other, other.v), shifts, shrink = 2)
        inRows(u.height) { rows ->
            for (i in rows.first * u.width until (rows.last + 1) * u.width) weight[i] = (weight[i] + WEIGHT).toByte()
        }
        shots++
    }

    private suspend fun load(picture: YuvPicture, from: ByteBuffer): ByteArray {
        inRows(u.height) { rows ->
            val buffer = line.get()!!
            for (row in rows) {
                from.copyRow(row, picture.uvStride, picture.uvPixelStride, u.width, colour, row * u.width, buffer)
            }
        }
        return colour
    }

    private suspend fun add(plane: Plane, source: ByteArray, shifts: TileShifts, shrink: Int) {
        val cell = shifts.tile / shrink
        inRows((plane.height + cell - 1) / cell) { rows ->
            for (row in rows) for (column in 0 until (plane.width + cell - 1) / cell) {
                addCell(plane, source, shifts, shrink, cell, column, row)
            }
        }
    }

    /** One square between four points of the shifts. */
    private fun addCell(
        plane: Plane,
        source: ByteArray,
        shifts: TileShifts,
        shrink: Int,
        cell: Int,
        column: Int,
        row: Int,
    ) {
        val point = row * shifts.columns + column
        val points = intArrayOf(point, point + 1, point + shifts.columns, point + shifts.columns + 1)
        val dx = IntArray(4) { Math.round(shifts.dx[points[it]] / shrink) }
        val dy = IntArray(4) { Math.round(shifts.dy[points[it]] / shrink) }
        val left = column * cell
        val top = row * cell
        val lastX = plane.width - 1
        val lastY = plane.height - 1
        for (y in top until minOf(top + cell, plane.height)) {
            val down = (y - top) * 2 + 1
            val row0 = (y + dy[0]).coerceIn(0, lastY) * plane.width
            val row1 = (y + dy[1]).coerceIn(0, lastY) * plane.width
            val row2 = (y + dy[2]).coerceIn(0, lastY) * plane.width
            val row3 = (y + dy[3]).coerceIn(0, lastY) * plane.width
            for (x in left until minOf(left + cell, plane.width)) {
                val across = (x - left) * 2 + 1
                val w1 = across * (2 * cell - down)
                val w2 = (2 * cell - across) * down
                val w3 = across * down
                val w0 = 4 * cell * cell - w1 - w2 - w3
                val value = w0 * (source[row0 + (x + dx[0]).coerceIn(0, lastX)].toInt() and 0xFF) +
                    w1 * (source[row1 + (x + dx[1]).coerceIn(0, lastX)].toInt() and 0xFF) +
                    w2 * (source[row2 + (x + dx[2]).coerceIn(0, lastX)].toInt() and 0xFF) +
                    w3 * (source[row3 + (x + dx[3]).coerceIn(0, lastX)].toInt() and 0xFF)
                val at = y * plane.width + x
                plane.sum[at] = (plane.sum[at] + value * WEIGHT / (4 * cell * cell)).toShort()
            }
        }
    }

    private companion object {
        const val WEIGHT = 16

        /** One less, so that all weights together still fit into 8 bits. */
        const val BASE_WEIGHT = 15
        const val MOST = 16
    }
}
