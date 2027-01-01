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
    PANORAMA,
    VIDEO,
    ;

    val takesPhotos get() = this == PHOTO || this == PRO || this == PANORAMA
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
    /** Only the part of the sensor that photos come from. */
    val sensorWidthMm: Float,
    val sensorHeightMm: Float,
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
    /** Automatic exposure can be held where it is. */
    val canLockExposure: Boolean,
    /** White balance can be held where it is. */
    val canLockWhiteBalance: Boolean,
    /** Frame times can be compared with those of the motion sensors. */
    val hasSensorClock: Boolean,
) {
    /** The largest uncompressed photos that several can be merged of, or null if the lens has none. */
    val mergeSize: PixelSize?
        get() = largestUncompressed(LEAST_TO_MERGE)

    /** Merging needs shots that are all exposed alike. */
    val canMerge get() = manualSensor && mergeSize != null

    /** The largest uncompressed photos that a panorama can be joined of, or null if the lens has none. */
    val turnSize: PixelSize?
        get() = largestUncompressed(LEAST_FOR_TURN)

    /** All photos of a turn need the same exposure, set by hand or held by the camera, and the same colours. */
    val canTurn
        get() = facing == Facing.BACK && turnSize != null && (manualSensor || canLockExposure) &&
            canLockWhiteBalance && knowsAngle

    /** Some cameras report 0 for what they do not know. */
    private val knowsAngle get() = focalLengthMm > 0 && sensorWidthMm > 0 && sensorHeightMm > 0

    private fun largestUncompressed(least: Long) =
        (yuvSizes + slowYuvSizes).filter { it.width.toLong() * it.height in least..MOST_TO_MERGE }
            .maxByOrNull { it.width.toLong() * it.height }

    private companion object {
        /** Less is a picture for the screen, not a photo. */
        const val LEAST_TO_MERGE = 2_000_000L

        /** A panorama is made of many, so each may be smaller. */
        const val LEAST_FOR_TURN = 900_000L

        /** More would not fit into memory several times. */
        const val MOST_TO_MERGE = 16_800_000L
    }
}

/** The part of a sensor's [physicalMm] that [used] of [total] pixels take up, or all of it if the numbers make no sense. */
internal fun usedMm(physicalMm: Float, used: Int, total: Int): Float =
    if (used in 1..total) physicalMm * used / total else physicalMm

/**
 * The focal length without zoom, measured in pixels of a photo of this [size]. A photo of another shape than the
 * sensor's is cut off either above and below or at the sides, and covers the other side of the sensor fully. That
 * side has more pixels to the millimetre than the cut one seems to have. Only for lenses that know their optics, as
 * all with [LensCapabilities.canTurn] do.
 */
fun LensCapabilities.focalPixels(size: PixelSize): Float {
    val long = maxOf(size.width, size.height) / maxOf(sensorWidthMm, sensorHeightMm)
    val short = minOf(size.width, size.height) / minOf(sensorWidthMm, sensorHeightMm)
    return focalLengthMm * maxOf(long, short)
}
