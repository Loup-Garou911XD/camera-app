// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.feature.scan

import android.graphics.Bitmap
import android.media.Image
import java.nio.ByteBuffer
import zxingcpp.BarcodeReader

/** The brightness of a picture, which is all that reading a code needs. */
internal class Luma(val bytes: ByteArray, val width: Int, val height: Int) {
    companion object {
        fun copyOf(image: Image): Luma =
            image.planes[0].let { copyOf(it.buffer, image.width, image.height, it.rowStride) }

        fun copyOf(source: ByteBuffer, width: Int, height: Int, rowStride: Int): Luma {
            val bytes = ByteArray(width * height)
            val from = source.duplicate()
            for (y in 0 until height) {
                from.position(y * rowStride)
                from.get(bytes, y * width, width)
            }
            return Luma(bytes, width, height)
        }
    }
}

/** Reads codes on the phone itself. Use it on one thread at a time. */
internal class BarcodeAnalyzer {
    private val reader = BarcodeReader(
        BarcodeReader.Options().apply {
            tryHarder = true
            tryRotate = true
            tryInvert = true
            tryDownscale = true
            maxNumberOfSymbols = 1
        },
    )
    private var bitmap: Bitmap? = null

    fun decode(luma: Luma): String? {
        val picture = bitmap?.takeIf { it.width == luma.width && it.height == luma.height }
            ?: Bitmap.createBitmap(luma.width, luma.height, Bitmap.Config.ALPHA_8).also { bitmap = it }
        picture.copyPixelsFromBuffer(ByteBuffer.wrap(rowsFor(picture.rowBytes, luma)))
        return reader.read(picture).firstOrNull()?.text?.ifEmpty { null }
    }

    /** Bitmaps may need unused bytes after each row. */
    private fun rowsFor(rowBytes: Int, luma: Luma): ByteArray {
        if (rowBytes == luma.width) return luma.bytes
        val rows = ByteArray(rowBytes * luma.height)
        for (y in 0 until luma.height) {
            luma.bytes.copyInto(rows, y * rowBytes, y * luma.width, (y + 1) * luma.width)
        }
        return rows
    }
}
