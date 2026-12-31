// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.core.media

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorSpace
import android.graphics.Paint
import io.github.loupgarou911xd.camera.core.settings.PixelSize
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/** Less is not visible, and more is probably meant that way and would cost too much of the picture. */
private val STRAIGHTENED = 0.3f..15f

/** Whether a photo that is off by [tilt] degrees is worth turning. */
fun canStraighten(tilt: Float): Boolean = abs(tilt) in STRAIGHTENED

/** The largest straight picture of the same shape inside one of this size that is turned by [degrees]. */
internal fun straightCrop(width: Int, height: Int, degrees: Float): PixelSize {
    val angle = Math.toRadians(abs(degrees).toDouble())
    val scale = minOf(
        width / (width * cos(angle) + height * sin(angle)),
        height / (width * sin(angle) + height * cos(angle)),
    )
    return PixelSize((width * scale).toInt(), (height * scale).toInt())
}

/**
 * Turns [bitmap] clockwise by [tilt] degrees and crops it to the largest straight picture of the same
 * shape. Returns [bitmap] itself if nothing has to change, and null if there is not enough memory.
 * Otherwise [bitmap] is recycled.
 */
internal fun straighten(
    bitmap: Bitmap,
    tilt: Float,
    allocate: (PixelSize, Bitmap) -> Bitmap = ::emptyLike,
): Bitmap? {
    if (!canStraighten(tilt)) return bitmap
    val size = straightCrop(bitmap.width, bitmap.height, tilt)
    val level = try {
        allocate(size, bitmap)
    } catch (_: OutOfMemoryError) {
        return null
    }
    Canvas(level).run {
        translate(size.width / 2f, size.height / 2f)
        rotate(tilt)
        drawBitmap(bitmap, -bitmap.width / 2f, -bitmap.height / 2f, Paint(Paint.FILTER_BITMAP_FLAG))
    }
    bitmap.recycle()
    return level
}

private fun emptyLike(size: PixelSize, original: Bitmap): Bitmap {
    val colors = original.colorSpace ?: ColorSpace.get(ColorSpace.Named.SRGB)
    return Bitmap.createBitmap(size.width, size.height, Bitmap.Config.ARGB_8888, original.hasAlpha(), colors)
}
