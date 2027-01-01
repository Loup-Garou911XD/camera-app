// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.core.media

import android.graphics.Bitmap
import android.location.Location
import io.github.loupgarou911xd.camera.core.settings.PrivacyLevel
import io.github.loupgarou911xd.camera.core.settings.StillFormat
import java.nio.ByteBuffer
import java.time.Instant

class YuvPlane(val buffer: ByteBuffer, val rowStride: Int, val pixelStride: Int)

/** A picture from the camera, not yet turned, or a finished one. */
sealed interface PhotoSource : AutoCloseable {
    class Jpeg(val bytes: ByteArray) : PhotoSource {
        override fun close() = Unit
    }

    /** Colour is at half the width and height, as in YUV_420_888. */
    class Yuv(
        val width: Int,
        val height: Int,
        val y: YuvPlane,
        val u: YuvPlane,
        val v: YuvPlane,
        private val onClose: () -> Unit = {},
    ) : PhotoSource {
        override fun close() = onClose()
    }

    /** The pixels of a picture, one row at a time. */
    interface Rows {
        val width: Int
        val height: Int

        /** Fills [argb] with row [y]. Several rows are asked for at the same time. */
        fun row(y: Int, argb: IntArray)
    }

    /**
     * Not yet turned, and finished only when it is saved. [make] is called once and may let go of everything that the
     * rows do not need. With [takesAllRoom], it needs so much memory that no other photo should be begun until it is saved.
     * [isReduced] means that it had to be made smaller already, because there was too little memory.
     */
    class Made(
        val make: suspend () -> Rows,
        val takesAllRoom: Boolean = false,
        val isReduced: Boolean = false,
        private val onClose: () -> Unit = {},
    ) : PhotoSource {
        override fun close() = onClose()
    }

    /** Made by the app and already upright, so it is neither turned nor straightened. */
    class Picture(val bitmap: Bitmap, private val onClose: () -> Unit = bitmap::recycle) : PhotoSource {
        override fun close() = onClose()
    }
}

data class PhotoMetadata(
    val iso: Int?,
    val exposureNs: Long?,
    val aperture: Float?,
    val focalLengthMm: Float?,
    val takenAt: Instant,
    val location: Location?,
)

/**
 * What to save of one shot: a photo, a RAW picture, or both under the same name. The photo is turned
 * clockwise by [rotation] degrees, then flipped left to right if [mirrored].
 */
data class PhotoJob(
    val source: PhotoSource?,
    val rotation: Int,
    val mirrored: Boolean,
    val metadata: PhotoMetadata?,
    val format: StillFormat,
    val quality: Int,
    val privacy: PrivacyLevel,
    val folderUri: String?,
    val raw: RawSource? = null,
    /** How far the upright photo must still turn clockwise to be level, in degrees. */
    val tilt: Float? = null,
    /** Replaces the usual file name, without an extension. */
    val name: String? = null,
)
