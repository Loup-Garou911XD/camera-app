// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.core.imaging

import java.nio.ByteBuffer

/**
 * An uncompressed picture as cameras deliver it, with colour at half the width and height. Rows start
 * [yStride] or [uvStride] bytes apart, and colour values of one row [uvPixelStride] bytes.
 */
class YuvPicture(
    val width: Int,
    val height: Int,
    val y: ByteBuffer,
    val yStride: Int,
    val u: ByteBuffer,
    val v: ByteBuffer,
    val uvStride: Int,
    val uvPixelStride: Int,
)

/** Copies [width] values of [row] to [at], leaving out padding and the other colour. */
internal fun ByteBuffer.copyRow(
    row: Int,
    stride: Int,
    pixelStride: Int,
    width: Int,
    into: ByteArray,
    at: Int,
    line: ByteArray,
) {
    val view = duplicate()
    view.position(row * stride)
    if (pixelStride == 1) {
        view.get(into, at, width)
        return
    }
    // The last row may end right after its last value.
    view.get(line, 0, minOf(line.size, view.remaining()))
    for (x in 0 until width) into[at + x] = line[x * pixelStride]
}
