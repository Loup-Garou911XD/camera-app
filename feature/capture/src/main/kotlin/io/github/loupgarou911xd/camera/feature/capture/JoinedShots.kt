// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.feature.capture

import io.github.loupgarou911xd.camera.core.camera.CapturedFrame
import io.github.loupgarou911xd.camera.core.camera.ImageData
import io.github.loupgarou911xd.camera.core.imaging.Attitude
import io.github.loupgarou911xd.camera.core.imaging.Panorama
import io.github.loupgarou911xd.camera.core.imaging.Strip
import io.github.loupgarou911xd.camera.core.imaging.YuvPicture
import io.github.loupgarou911xd.camera.core.media.PhotoSource
import java.nio.ByteBuffer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Joins the photos of a turn. Tests replace it, because photos need a real camera. */
interface ShotJoin {
    fun begin(view: LensView): Joining
}

/** The size of the photos as the camera stores them, and the focal length in their pixels. */
data class LensView(val focalPixels: Float, val width: Int, val height: Int) {
    /** The colours have half the size again, so both sides stay even. */
    fun halved() = LensView(focalPixels / 2, width / 4 * 2, height / 4 * 2)
}

/** Photos are added one at a time. */
interface Joining {
    /**
     * Joins one more photo. False if it does not fit, and then nothing has changed. The [attitude] belongs to the
     * picture as the camera stores it. A picture larger than the [LensView] is made smaller. The caller closes the
     * [frame] afterwards. If memory runs out, what was joined before is still there.
     */
    suspend fun add(frame: CapturedFrame, attitude: Attitude): Boolean

    /** From one end to the other. */
    val degrees: Float

    /** What is there so far, small, or null before the first photo. */
    fun strip(): Strip?

    /**
     * The panorama, already upright. It is finished when it is saved, and nothing may be added any more. [isReduced] if
     * there was too little memory for its full size.
     */
    fun picture(isReduced: Boolean = false): PhotoSource

    /** Lets go of everything if there will be no panorama. */
    fun discard()
}

class JoinedShots : ShotJoin {
    override fun begin(view: LensView): Joining = Join(view)

    private class Join(private val view: LensView) : Joining {
        private var panorama: Panorama? = Panorama(view.focalPixels, view.width, view.height, MOST_PIXELS)
        private var strip: Strip? = null

        override val degrees get() = panorama?.degrees ?: 0f

        override suspend fun add(frame: CapturedFrame, attitude: Attitude) = withContext(Dispatchers.Default) {
            val panorama = panorama ?: return@withContext false
            val picture = (frame.photo as? ImageData.Yuv)?.picture()?.fitting() ?: return@withContext false
            panorama.add(picture, attitude).also { if (it) strip = panorama.strip(STRIP_HEIGHT) }
        }

        private fun YuvPicture.fitting(): YuvPicture? = when {
            width == view.width && height == view.height -> this
            width / 4 * 2 == view.width && height / 4 * 2 == view.height -> halved()
            else -> null
        }

        override fun strip() = strip

        override fun picture(isReduced: Boolean) = PhotoSource.Made(
            make = {
                val joined = checkNotNull(panorama).finish()
                // From here on only the rows hold it, until they have been read.
                discard()
                object : PhotoSource.Rows {
                    override val width = joined.width
                    override val height = joined.height

                    override fun row(y: Int, argb: IntArray) = joined.row(y, argb)
                }
            },
            // What a turn and the saving need together is more than many phones have.
            takesAllRoom = true,
            isReduced = isReduced,
            onClose = ::discard,
        )

        override fun discard() {
            panorama = null
            strip = null
        }
    }

    companion object {
        /** More does not fit into the memory of many phones. */
        internal const val MOST_PIXELS = 24_000_000
        private const val STRIP_HEIGHT = 96
    }
}

/** Half as wide and high, without the last row and column if they have no neighbour. */
internal fun YuvPicture.halved(): YuvPicture {
    val width = width / 4 * 2
    val height = height / 4 * 2
    return YuvPicture(
        width, height,
        y.halved(width, height, yStride, 1), width,
        u.halved(width / 2, height / 2, uvStride, uvPixelStride), v.halved(width / 2, height / 2, uvStride, uvPixelStride),
        width / 2, 1,
    )
}

private fun ByteBuffer.halved(width: Int, height: Int, stride: Int, pixelStride: Int): ByteBuffer {
    val small = ByteArray(width * height)
    fun at(i: Int) = get(i).toInt() and 0xFF
    for (row in 0 until height) for (column in 0 until width) {
        val above = row * 2 * stride + column * 2 * pixelStride
        val below = above + stride
        small[row * width + column] = ((at(above) + at(above + pixelStride) + at(below) + at(below + pixelStride) + 2) / 4).toByte()
    }
    return ByteBuffer.wrap(small)
}
