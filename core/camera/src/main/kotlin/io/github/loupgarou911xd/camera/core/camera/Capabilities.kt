// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.core.camera

import io.github.loupgarou911xd.camera.core.settings.PixelSize
import io.github.loupgarou911xd.camera.core.settings.VideoProfile
import kotlinx.serialization.Serializable

@Serializable
data class LensId(val cameraId: String)

@Serializable
enum class Facing { BACK, FRONT, EXTERNAL }

enum class CaptureMode {
    SCAN,
    PHOTO,
    PRO,
    VIDEO,
    ;

    val takesPhotos get() = this == PHOTO || this == PRO
}

/** Everything the app needs to know about one camera, free of Android types. */
@Serializable
data class LensCapabilities(
    val id: LensId,
    val facing: Facing,
    val hardwareLevel: String,
    val isLogical: Boolean,
    val physicalIds: Set<String>,
    val focalLengthMm: Float,
    val sensorWidthMm: Float,
    val sensorOrientation: Int,
    val jpegSizes: List<PixelSize>,
    val yuvSizes: List<PixelSize>,
    /** Larger sizes that the camera delivers too slowly for bursts, which Android lists separately. */
    val slowJpegSizes: List<PixelSize>,
    val slowYuvSizes: List<PixelSize>,
    val previewSizes: List<PixelSize>,
    val videoProfiles: List<VideoProfile>,
    val hasFlash: Boolean,
    val zoomMin: Float,
    val zoomMax: Float,
    val usesZoomRatio: Boolean,
    val canMeterFocus: Boolean,
    val canMeterExposure: Boolean,
    val evMin: Int,
    val evMax: Int,
    val evStep: Float,
    val videoStabilization: Boolean,
    val manualSensor: Boolean,
    /** The limits of manual exposure. All zero without [manualSensor]. */
    val isoMin: Int,
    val isoMax: Int,
    val shutterMinNs: Long,
    val shutterMaxNs: Long,
    /** 0 means that focus is fixed. */
    val closestFocusDioptres: Float,
    /** White balance presets, without automatic and off. */
    val awbModes: List<Int>,
    val canSetTemperature: Boolean,
    val raw: Boolean,
    /** The full sensor picture, or null without [raw]. */
    val rawSize: PixelSize?,
    /** Whether the app can tell the camera how to turn light into brightness. */
    val plainCurve: Boolean,
) {
    /** The largest uncompressed photos that several can be merged of, or null if the lens has none. */
    val mergeSize: PixelSize?
        get() = (yuvSizes + slowYuvSizes).filter { it.width.toLong() * it.height in LEAST_TO_MERGE..MOST_TO_MERGE }
            .maxByOrNull { it.width.toLong() * it.height }

    /** Merging needs shots that are all exposed alike. */
    val canMerge get() = manualSensor && mergeSize != null

    private companion object {
        /** Less is a picture for the screen, not a photo. */
        const val LEAST_TO_MERGE = 2_000_000L

        /** More would not fit into memory several times. */
        const val MOST_TO_MERGE = 16_800_000L
    }
}
