// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.core.media

import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.DngCreator
import android.media.Image
import io.github.loupgarou911xd.camera.core.settings.PrivacyLevel
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** The sensor's own data for one shot. */
interface RawSource : AutoCloseable

class CameraRaw(
    val picture: Image,
    val characteristics: CameraCharacteristics,
    val result: CaptureResult,
    private val onClose: () -> Unit,
) : RawSource {
    override fun close() = onClose()
}

interface DngWriter {
    /** Returns the finished file. Throws [SanitizeException] if a private file cannot be cleaned. */
    suspend fun write(raw: RawSource, rotation: Int, privacy: PrivacyLevel, metadata: PhotoMetadata?): ByteArray
}

class AndroidDngWriter : DngWriter {
    override suspend fun write(
        raw: RawSource,
        rotation: Int,
        privacy: PrivacyLevel,
        metadata: PhotoMetadata?,
    ): ByteArray = withContext(Dispatchers.Default) {
        require(raw is CameraRaw) { "Not a picture from the camera" }
        val picture = raw.picture
        val file = GrowingFile(picture.width * picture.height * BYTES_PER_PIXEL + ROOM_FOR_TAGS)
        DngCreator(raw.characteristics, raw.result).use { creator ->
            creator.setOrientation(exifOrientation(rotation, mirrored = false))
            if (privacy == PrivacyLevel.STANDARD) metadata?.location?.let(creator::setLocation)
            creator.writeImage(file, picture)
        }
        file.finish().also { if (privacy == PrivacyLevel.PRIVATE) DngSanitizer.sanitize(it) }
    }

    /** Large enough from the start, because growing would need the memory for several copies. */
    private class GrowingFile(size: Int) : ByteArrayOutputStream(size) {
        fun finish(): ByteArray = if (count == buf.size) buf else buf.copyOf(count)
    }

    private companion object {
        const val BYTES_PER_PIXEL = 2
        const val ROOM_FOR_TAGS = 256 * 1024
    }
}
