// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.core.media

import android.location.Location
import io.github.loupgarou911xd.camera.core.settings.PrivacyLevel
import io.github.loupgarou911xd.camera.core.settings.StillFormat
import java.nio.ByteBuffer
import java.time.Instant

class YuvPlane(val buffer: ByteBuffer, val rowStride: Int, val pixelStride: Int)

/** An unrotated picture from the camera. */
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
}

data class PhotoMetadata(
    val iso: Int?,
    val exposureNs: Long?,
    val aperture: Float?,
    val focalLengthMm: Float?,
    val takenAt: Instant,
    val location: Location?,
)

/** The picture is turned clockwise by [rotation] degrees, then flipped left to right if [mirrored]. */
data class PhotoJob(
    val source: PhotoSource,
    val rotation: Int,
    val mirrored: Boolean,
    val metadata: PhotoMetadata?,
    val format: StillFormat,
    val quality: Int,
    val privacy: PrivacyLevel,
    val folderUri: String?,
)
