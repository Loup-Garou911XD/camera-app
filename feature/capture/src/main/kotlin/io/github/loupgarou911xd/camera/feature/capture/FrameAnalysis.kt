// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.feature.capture

import android.media.Image
import java.nio.ByteBuffer
import kotlin.math.abs

/** The brightness of a picture, one byte per pixel. Rows start [rowStride] bytes apart. */
internal class LumaFrame(val width: Int, val height: Int, val rowStride: Int, val pixels: ByteBuffer) {
    /** The last row may end without padding. */
    fun readRow(row: Int, into: ByteArray) {
        val view = pixels.duplicate()
        view.position(row * rowStride)
        view.get(into, 0, width)
    }

    companion object {
        /** The camera takes [image] back, so its brightness is copied. */
        fun copyOf(image: Image): LumaFrame {
            val plane = image.planes[0]
            val source = plane.buffer.duplicate()
            source.rewind()
            val copy = ByteBuffer.allocate(source.remaining())
            copy.put(source)
            return LumaFrame(image.width, image.height, plane.rowStride, copy)
        }
    }
}

private const val BINS = 64
private const val BIN_SHIFT = 2

/** How many pixels have each brightness, from black to white. */
internal fun histogram(frame: LumaFrame): IntArray {
    val bins = IntArray(BINS)
    val row = ByteArray(frame.width)
    for (y in 0 until frame.height) {
        frame.readRow(y, row)
        for (luma in row) bins[(luma.toInt() and 0xFF) shr BIN_SHIFT]++
    }
    return bins
}

/** Weights add up to 4 on each side, so a clean step of 40 levels is enough. Soft or noisy areas stay below. */
private const val SHARP = 160

/** Sets [into] to 1 where the picture has a sharp edge and to 0 elsewhere, using a 3x3 Sobel filter. */
internal fun edges(frame: LumaFrame, into: ByteArray) {
    val width = frame.width
    into.fill(0, 0, width * frame.height)
    // The outermost pixels have no neighbours to compare with.
    if (width < 3 || frame.height < 3) return
    var above = ByteArray(width)
    var row = ByteArray(width)
    var below = ByteArray(width)
    frame.readRow(0, row)
    frame.readRow(1, below)
    for (y in 1 until frame.height - 1) {
        val unused = above
        above = row
        row = below
        below = unused
        frame.readRow(y + 1, below)
        for (x in 1 until width - 1) {
            val topLeft = above[x - 1].toInt() and 0xFF
            val topRight = above[x + 1].toInt() and 0xFF
            val bottomLeft = below[x - 1].toInt() and 0xFF
            val bottomRight = below[x + 1].toInt() and 0xFF
            val across = topRight + bottomRight - topLeft - bottomLeft +
                2 * ((row[x + 1].toInt() and 0xFF) - (row[x - 1].toInt() and 0xFF))
            val down = bottomLeft + bottomRight - topLeft - topRight +
                2 * ((below[x].toInt() and 0xFF) - (above[x].toInt() and 0xFF))
            if (abs(across) + abs(down) >= SHARP) into[y * width + x] = 1
        }
    }
}

private const val NEARLY_WHITE = 250

/** Sets [into] to 1 where the picture is so bright that details may be lost, and to 0 elsewhere. */
internal fun bright(frame: LumaFrame, into: ByteArray) {
    val row = ByteArray(frame.width)
    for (y in 0 until frame.height) {
        frame.readRow(y, row)
        val start = y * frame.width
        for (x in row.indices) into[start + x] = if (row[x].toInt() and 0xFF >= NEARLY_WHITE) 1 else 0
    }
}
