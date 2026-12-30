// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.core.camera

import io.github.loupgarou911xd.camera.core.settings.PixelSize
import io.github.loupgarou911xd.camera.core.settings.VideoProfile

/** A main rear camera; tests override only what they care about. */
fun testLens(
    id: String = "0",
    facing: Facing = Facing.BACK,
    focalLengthMm: Float = 5f,
    isLogical: Boolean = false,
    zoomMin: Float = 1f,
    zoomMax: Float = 10f,
    jpegSizes: List<PixelSize> = listOf(PixelSize(4000, 3000), PixelSize(1920, 1080)),
    yuvSizes: List<PixelSize> = listOf(PixelSize(4000, 3000), PixelSize(1280, 720), PixelSize(640, 480)),
    slowJpegSizes: List<PixelSize> = emptyList(),
    slowYuvSizes: List<PixelSize> = emptyList(),
    previewSizes: List<PixelSize> = listOf(
        PixelSize(3840, 2160),
        PixelSize(1920, 1080),
        PixelSize(1440, 1080),
        PixelSize(1280, 720),
        PixelSize(960, 720),
        PixelSize(640, 480),
    ),
    videoProfiles: List<VideoProfile> = emptyList(),
) = LensCapabilities(
    id = LensId(id),
    facing = facing,
    hardwareLevel = "FULL",
    isLogical = isLogical,
    physicalIds = emptySet(),
    focalLengthMm = focalLengthMm,
    sensorWidthMm = 8f,
    sensorOrientation = 90,
    jpegSizes = jpegSizes,
    yuvSizes = yuvSizes,
    slowJpegSizes = slowJpegSizes,
    slowYuvSizes = slowYuvSizes,
    previewSizes = previewSizes,
    videoProfiles = videoProfiles,
    hasFlash = true,
    zoomMin = zoomMin,
    zoomMax = zoomMax,
    usesZoomRatio = true,
    canMeterFocus = true,
    canMeterExposure = true,
    evMin = -12,
    evMax = 12,
    evStep = 1 / 6f,
    videoStabilization = true,
    manualSensor = true,
    raw = true,
)
