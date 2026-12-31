// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.core.camera.camera2

import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.params.ColorSpaceTransform
import io.github.loupgarou911xd.camera.core.camera.ColorCalibration

/** Null if the camera does not describe its colours, or does not accept gains from the app. */
internal fun CameraCharacteristics.colorCalibration(): ColorCalibration? {
    val features = this[CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES] ?: return null
    if (CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_POST_PROCESSING !in features) return null
    return ColorCalibration(
        kelvin1 = kelvinOf(this[CameraCharacteristics.SENSOR_REFERENCE_ILLUMINANT1] ?: return null),
        toSensor1 = this[CameraCharacteristics.SENSOR_COLOR_TRANSFORM1]?.rows() ?: return null,
        forward1 = this[CameraCharacteristics.SENSOR_FORWARD_MATRIX1]?.rows() ?: return null,
        kelvin2 = this[CameraCharacteristics.SENSOR_REFERENCE_ILLUMINANT2]?.let { kelvinOf(it.toInt()) },
        toSensor2 = this[CameraCharacteristics.SENSOR_COLOR_TRANSFORM2]?.rows(),
        forward2 = this[CameraCharacteristics.SENSOR_FORWARD_MATRIX2]?.rows(),
    ).takeIf { it.isUsable }
}

private fun ColorSpaceTransform.rows() = List(9) { getElement(it % 3, it / 3).toFloat() }

private fun kelvinOf(illuminant: Int) = when (illuminant) {
    CameraMetadata.SENSOR_REFERENCE_ILLUMINANT1_TUNGSTEN,
    CameraMetadata.SENSOR_REFERENCE_ILLUMINANT1_STANDARD_A,
    -> 2_856

    CameraMetadata.SENSOR_REFERENCE_ILLUMINANT1_ISO_STUDIO_TUNGSTEN -> 3_200
    CameraMetadata.SENSOR_REFERENCE_ILLUMINANT1_FLUORESCENT,
    CameraMetadata.SENSOR_REFERENCE_ILLUMINANT1_COOL_WHITE_FLUORESCENT,
    -> 4_230

    CameraMetadata.SENSOR_REFERENCE_ILLUMINANT1_WHITE_FLUORESCENT -> 3_450
    CameraMetadata.SENSOR_REFERENCE_ILLUMINANT1_STANDARD_B -> 4_874
    CameraMetadata.SENSOR_REFERENCE_ILLUMINANT1_D50,
    CameraMetadata.SENSOR_REFERENCE_ILLUMINANT1_DAY_WHITE_FLUORESCENT,
    -> 5_003

    CameraMetadata.SENSOR_REFERENCE_ILLUMINANT1_D65,
    CameraMetadata.SENSOR_REFERENCE_ILLUMINANT1_DAYLIGHT_FLUORESCENT,
    CameraMetadata.SENSOR_REFERENCE_ILLUMINANT1_CLOUDY_WEATHER,
    -> 6_504

    CameraMetadata.SENSOR_REFERENCE_ILLUMINANT1_STANDARD_C -> 6_774
    CameraMetadata.SENSOR_REFERENCE_ILLUMINANT1_D75,
    CameraMetadata.SENSOR_REFERENCE_ILLUMINANT1_SHADE,
    -> 7_504

    else -> 5_503
}
