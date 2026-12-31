// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.core.media

import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CaptureResult
import android.media.Image
import io.github.loupgarou911xd.camera.core.settings.PrivacyLevel
import java.io.IOException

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
    override suspend fun write(raw: RawSource, rotation: Int, privacy: PrivacyLevel, metadata: PhotoMetadata?): ByteArray =
        throw IOException("RAW files cannot be written yet")
}
