// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.core.camera.camera2

import android.graphics.ImageFormat
import android.hardware.camera2.CameraAccessException
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraCharacteristics.Key
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.os.Build
import android.util.Size
import android.view.SurfaceHolder
import io.github.loupgarou911xd.camera.core.camera.Facing
import io.github.loupgarou911xd.camera.core.camera.LensCapabilities
import io.github.loupgarou911xd.camera.core.camera.LensId
import io.github.loupgarou911xd.camera.core.settings.PixelSize

/** Reads what each camera can do. Cameras that cannot take ordinary pictures are left out. */
class CapabilityReader(private val manager: CameraManager) {
    fun readAll(): List<LensCapabilities> = manager.cameraIdList.mapNotNull { id ->
        try {
            read(id, manager.getCameraCharacteristics(id))
        } catch (_: CameraAccessException) {
            null
        }
    }

    private fun read(id: String, info: CameraCharacteristics): LensCapabilities? {
        val features = info[CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES] ?: return null
        if (CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_BACKWARD_COMPATIBLE !in features) return null
        val streams = info[CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP] ?: return null

        val previewSizes = streams.getOutputSizes(SurfaceHolder::class.java).toPixelSizes()
        val jpegSizes = streams.getOutputSizes(ImageFormat.JPEG).toPixelSizes()
        if (previewSizes.isEmpty() || jpegSizes.isEmpty()) return null

        val zoomRatio =
            if (Build.VERSION.SDK_INT >= 30) info[CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE] else null
        val exposure = info[CameraCharacteristics.CONTROL_AE_COMPENSATION_RANGE]
        val autoFocus = info[CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES] ?: IntArray(0)

        return LensCapabilities(
            id = LensId(id),
            facing = when (info[CameraCharacteristics.LENS_FACING]) {
                CameraMetadata.LENS_FACING_FRONT -> Facing.FRONT
                CameraMetadata.LENS_FACING_EXTERNAL -> Facing.EXTERNAL
                else -> Facing.BACK
            },
            hardwareLevel = levelName(info[CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL]),
            isLogical = CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_LOGICAL_MULTI_CAMERA in features,
            physicalIds = info.physicalCameraIds,
            focalLengthMm = info[CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS]?.firstOrNull() ?: 0f,
            sensorWidthMm = info[CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE]?.width ?: 0f,
            sensorOrientation = info[CameraCharacteristics.SENSOR_ORIENTATION] ?: 0,
            jpegSizes = jpegSizes,
            yuvSizes = streams.getOutputSizes(ImageFormat.YUV_420_888).toPixelSizes(),
            slowJpegSizes = streams.getHighResolutionOutputSizes(ImageFormat.JPEG).toPixelSizes(),
            slowYuvSizes = streams.getHighResolutionOutputSizes(ImageFormat.YUV_420_888).toPixelSizes(),
            previewSizes = previewSizes,
            videoProfiles = emptyList(),
            hasFlash = info[CameraCharacteristics.FLASH_INFO_AVAILABLE] == true,
            zoomMin = zoomRatio?.lower ?: 1f,
            zoomMax = zoomRatio?.upper
                ?: info[CameraCharacteristics.SCALER_AVAILABLE_MAX_DIGITAL_ZOOM]
                ?: 1f,
            usesZoomRatio = zoomRatio != null,
            canMeterFocus = info.count(CameraCharacteristics.CONTROL_MAX_REGIONS_AF) > 0 &&
                CameraMetadata.CONTROL_AF_MODE_AUTO in autoFocus,
            canMeterExposure = info.count(CameraCharacteristics.CONTROL_MAX_REGIONS_AE) > 0,
            evMin = exposure?.lower ?: 0,
            evMax = exposure?.upper ?: 0,
            evStep = info[CameraCharacteristics.CONTROL_AE_COMPENSATION_STEP]?.toFloat() ?: 0f,
            videoStabilization = CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_ON in
                (info[CameraCharacteristics.CONTROL_AVAILABLE_VIDEO_STABILIZATION_MODES] ?: IntArray(0)),
            manualSensor = CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR in features,
            raw = CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_RAW in features,
        )
    }

    private fun CameraCharacteristics.count(key: Key<Int>) = this[key] ?: 0

    private fun Array<Size>?.toPixelSizes() = orEmpty().map { PixelSize(it.width, it.height) }

    private fun levelName(level: Int?) = when (level) {
        CameraMetadata.INFO_SUPPORTED_HARDWARE_LEVEL_LEGACY -> "LEGACY"
        CameraMetadata.INFO_SUPPORTED_HARDWARE_LEVEL_LIMITED -> "LIMITED"
        CameraMetadata.INFO_SUPPORTED_HARDWARE_LEVEL_FULL -> "FULL"
        CameraMetadata.INFO_SUPPORTED_HARDWARE_LEVEL_3 -> "LEVEL_3"
        CameraMetadata.INFO_SUPPORTED_HARDWARE_LEVEL_EXTERNAL -> "EXTERNAL"
        else -> "UNKNOWN"
    }
}
