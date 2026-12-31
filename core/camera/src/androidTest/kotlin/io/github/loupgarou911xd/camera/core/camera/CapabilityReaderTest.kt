// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.core.camera

import android.graphics.ImageFormat
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.loupgarou911xd.camera.core.camera.camera2.CapabilityReader
import io.github.loupgarou911xd.camera.core.settings.PixelSize
import io.github.loupgarou911xd.camera.core.settings.StillFormat
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/** Needs no camera permission. */
@RunWith(AndroidJUnit4::class)
class CapabilityReaderTest {
    private val manager =
        InstrumentationRegistry.getInstrumentation().targetContext.getSystemService(CameraManager::class.java)

    @Test
    fun photosUseTheLargestSizeTheCameraOffers() {
        for (lens in CapabilityReader(manager).readAll()) {
            val streams = manager.getCameraCharacteristics(lens.id.cameraId)
                .get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)!!
            for ((format, code) in listOf(StillFormat.JPEG to ImageFormat.JPEG, StillFormat.PNG to ImageFormat.YUV_420_888)) {
                val offered = listOfNotNull(streams.getOutputSizes(code), streams.getHighResolutionOutputSizes(code))
                    .flatMap { it.toList() }
                val largest = offered.maxOf { it.width.toLong() * it.height }
                val planned: PixelSize = StreamPlanner
                    .plans(lens, SessionConfig(lens.id, CaptureMode.PHOTO, format, video = null)).first().still!!
                assertEquals("${lens.id} $format", largest, planned.width.toLong() * planned.height)
            }
        }
    }
}
