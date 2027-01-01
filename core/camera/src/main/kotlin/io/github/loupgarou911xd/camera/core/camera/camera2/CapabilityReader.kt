// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.core.camera.camera2

import android.graphics.ImageFormat
import android.hardware.camera2.CameraAccessException
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraCharacteristics.Key
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.params.StreamConfigurationMap
import android.media.CamcorderProfile
import android.media.MediaCodecInfo.VideoCapabilities
import android.media.MediaCodecList
import android.media.MediaFormat
import android.media.MediaRecorder
import android.os.Build
import android.util.Size
import android.view.SurfaceHolder
import io.github.loupgarou911xd.camera.core.camera.Facing
import io.github.loupgarou911xd.camera.core.camera.LensCapabilities
import io.github.loupgarou911xd.camera.core.camera.LensId
import io.github.loupgarou911xd.camera.core.camera.VideoProfiles
import io.github.loupgarou911xd.camera.core.camera.usedMm
import io.github.loupgarou911xd.camera.core.settings.PixelSize
import io.github.loupgarou911xd.camera.core.settings.VideoCodec
import io.github.loupgarou911xd.camera.core.settings.VideoProfile
import kotlin.math.roundToInt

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
        val iso = info[CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE]
        val shutter = info[CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE]
        val isManual = CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR in features &&
            iso != null && shutter != null
        val canFocusByHand = isManual && CameraMetadata.CONTROL_AF_MODE_OFF in autoFocus

        val sensor = info[CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE]
        val pixels = info[CameraCharacteristics.SENSOR_INFO_PIXEL_ARRAY_SIZE]
        val active = info[CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE]

        val rawSize = streams.getOutputSizes(ImageFormat.RAW_SENSOR).toPixelSizes()
            .maxByOrNull { it.width.toLong() * it.height }
            ?.takeIf { CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_RAW in features }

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
            // Android gives the size of all pixels, but photos come only from the active ones.
            sensorWidthMm = usedMm(sensor?.width ?: 0f, active?.width() ?: 0, pixels?.width ?: 0),
            sensorHeightMm = usedMm(sensor?.height ?: 0f, active?.height() ?: 0, pixels?.height ?: 0),
            sensorOrientation = info[CameraCharacteristics.SENSOR_ORIENTATION] ?: 0,
            jpegSizes = jpegSizes,
            yuvSizes = streams.getOutputSizes(ImageFormat.YUV_420_888).toPixelSizes(),
            slowJpegSizes = streams.getHighResolutionOutputSizes(ImageFormat.JPEG).toPixelSizes(),
            slowYuvSizes = streams.getHighResolutionOutputSizes(ImageFormat.YUV_420_888).toPixelSizes(),
            previewSizes = previewSizes,
            videoProfiles = videoProfiles(id, info, streams),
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
            manualSensor = isManual,
            isoMin = iso?.lower?.takeIf { isManual } ?: 0,
            isoMax = iso?.upper?.takeIf { isManual } ?: 0,
            shutterMinNs = shutter?.lower?.takeIf { isManual } ?: 0,
            shutterMaxNs = shutter?.upper?.takeIf { isManual } ?: 0,
            closestFocusDioptres =
                info[CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE]?.takeIf { canFocusByHand } ?: 0f,
            awbModes = info[CameraCharacteristics.CONTROL_AWB_AVAILABLE_MODES].orEmpty()
                .filter { it != CameraMetadata.CONTROL_AWB_MODE_OFF && it != CameraMetadata.CONTROL_AWB_MODE_AUTO },
            canSetTemperature = info.colorCalibration() != null,
            raw = rawSize != null,
            rawSize = rawSize,
            canLockExposure = info[CameraCharacteristics.CONTROL_AE_LOCK_AVAILABLE] == true,
            canLockWhiteBalance = info[CameraCharacteristics.CONTROL_AWB_LOCK_AVAILABLE] == true,
            hasSensorClock = info[CameraCharacteristics.SENSOR_INFO_TIMESTAMP_SOURCE] ==
                CameraMetadata.SENSOR_INFO_TIMESTAMP_SOURCE_REALTIME,
        )
    }

    private fun videoProfiles(
        id: String,
        info: CameraCharacteristics,
        streams: StreamConfigurationMap,
    ): List<VideoProfile> {
        val fastest = streams.getOutputSizes(MediaRecorder::class.java).orEmpty().associate { size ->
            val frameNs = streams.getOutputMinFrameDuration(MediaRecorder::class.java, size)
            PixelSize(size.width, size.height) to if (frameNs > 0) (1e9 / frameNs).roundToInt() else 30
        }
        val rates = info[CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES].orEmpty().map { it.upper }.toSet()
        val bitRates = QUALITIES.mapNotNull { bitRateOf(id, it) }.toMap()
        return VideoProfiles.select(bitRates, fastest, rates, encoders.keys).filter { profile ->
            encoders.getValue(profile.codec).any {
                it.areSizeAndRateSupported(profile.size.width, profile.size.height, profile.fps.toDouble())
            }
        }
    }

    /** The phone maker's own size and H.264 bit rate for a quality level. */
    private fun bitRateOf(id: String, quality: Int): Pair<PixelSize, Int>? {
        val camera = id.toIntOrNull() ?: return null
        if (!CamcorderProfile.hasProfile(camera, quality)) return null
        @Suppress("DEPRECATION")
        val profile = CamcorderProfile.get(camera, quality) ?: return null
        val isHevc = profile.videoCodec == MediaRecorder.VideoEncoder.HEVC
        val bitRate = if (isHevc) profile.videoBitRate / 3 * 5 else profile.videoBitRate
        return PixelSize(profile.videoFrameWidth, profile.videoFrameHeight) to bitRate
    }

    private val encoders: Map<VideoCodec, List<VideoCapabilities>> by lazy {
        val all = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.filter { it.isEncoder }
        mapOf(
            VideoCodec.H264 to MediaFormat.MIMETYPE_VIDEO_AVC,
            VideoCodec.HEVC to MediaFormat.MIMETYPE_VIDEO_HEVC,
        ).mapValues { (_, mime) ->
            all.filter { mime in it.supportedTypes }.mapNotNull { it.getCapabilitiesForType(mime).videoCapabilities }
        }.filterValues { it.isNotEmpty() }
    }

    private fun IntArray?.orEmpty() = this ?: IntArray(0)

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

    private companion object {
        val QUALITIES = listOf(
            CamcorderProfile.QUALITY_2160P,
            CamcorderProfile.QUALITY_1080P,
            CamcorderProfile.QUALITY_720P,
            CamcorderProfile.QUALITY_480P,
        )
    }
}
