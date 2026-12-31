// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.feature.capture

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.ImageFormat
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.SessionConfiguration
import android.hardware.camera2.params.TonemapCurve
import android.media.Image
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlin.math.pow
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Takes one shot with each way of asking for plain pictures and logs how bright it is, because some phones get
 * custom brightness curves wrong. Runs only with `-e compareSettings true`; `iso` and `shutterUs` make the
 * emulator's bright scene dark. Saves nothing.
 */
@RunWith(AndroidJUnit4::class)
class CompareSettingsTest {
    private val thread = HandlerThread("compare").apply { start() }
    private val handler = Handler(thread.looper)

    private fun gamma(count: Int): CaptureRequest.Builder.() -> Unit = {
        val points = FloatArray(count * 2) { i -> (i / 2 / (count - 1f)).let { if (i % 2 == 0) it.pow(2.2f) else it } }
        curve(points)
    }

    private fun evenGamma(count: Int): CaptureRequest.Builder.() -> Unit = {
        curve(FloatArray(count * 2) { i -> (i / 2 / (count - 1f)).let { if (i % 2 == 0) it else it.pow(1 / 2.2f) } })
    }

    private fun CaptureRequest.Builder.curve(points: FloatArray) {
        set(CaptureRequest.TONEMAP_MODE, CaptureRequest.TONEMAP_MODE_CONTRAST_CURVE)
        set(CaptureRequest.TONEMAP_CURVE, TonemapCurve(points, points, points))
    }

    private val noSmoothing: CaptureRequest.Builder.() -> Unit = {
        set(CaptureRequest.NOISE_REDUCTION_MODE, CaptureRequest.NOISE_REDUCTION_MODE_OFF)
    }
    private val noSharpening: CaptureRequest.Builder.() -> Unit = { set(CaptureRequest.EDGE_MODE, CaptureRequest.EDGE_MODE_OFF) }

    @SuppressLint("MissingPermission")
    @Test
    fun compare() = runBlocking {
        assumeTrue("Only on request", InstrumentationRegistry.getArguments().getString("compareSettings") == "true")
        val manager = ApplicationProvider.getApplicationContext<Context>().getSystemService(CameraManager::class.java)
        val id = manager.cameraIdList.first()
        val info = manager.getCameraCharacteristics(id)
        val most = info[CameraCharacteristics.TONEMAP_MAX_CURVE_POINTS] ?: 64
        val size = info[CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP]!!.getOutputSizes(ImageFormat.YUV_420_888)
            .filter { it.width * it.height <= 16_800_000 }.maxBy { it.width * it.height }
        val reader = ImageReader.newInstance(size.width, size.height, ImageFormat.YUV_420_888, 2)
        val opened = CompletableDeferred<CameraDevice>()
        manager.openCamera(id, object : CameraDevice.StateCallback() {
            override fun onOpened(camera: CameraDevice) = Unit.also { opened.complete(camera) }
            override fun onDisconnected(camera: CameraDevice) = Unit.also { opened.completeExceptionally(IllegalStateException("lost")) }
            override fun onError(camera: CameraDevice, error: Int) = Unit.also { opened.completeExceptionally(IllegalStateException("$error")) }
        }, handler)
        val camera = withTimeout(10_000) { opened.await() }
        try {
            val ready = CompletableDeferred<CameraCaptureSession>()
            camera.createCaptureSession(
                SessionConfiguration(
                    SessionConfiguration.SESSION_REGULAR, listOf(OutputConfiguration(reader.surface)), { handler.post(it) },
                    object : CameraCaptureSession.StateCallback() {
                        override fun onConfigured(session: CameraCaptureSession) = Unit.also { ready.complete(session) }
                        override fun onConfigureFailed(session: CameraCaptureSession) =
                            Unit.also { ready.completeExceptionally(IllegalStateException("refused")) }
                    },
                ),
            )
            val session = withTimeout(10_000) { ready.await() }
            val ways = listOf<Pair<String, CaptureRequest.Builder.() -> Unit>>(
                "as the camera likes" to {},
                "no smoothing" to noSmoothing,
                "no sharpening" to noSharpening,
                "neither" to { noSmoothing(); noSharpening() },
                "curve of 64 points" to gamma(64),
                "curve of $most points" to gamma(most),
                "even curve of $most points" to evenGamma(most),
                "neither, curve of $most points" to { noSmoothing(); noSharpening(); gamma(most)() },
            )
            for ((name, change) in ways) Log.i("CompareSettings", "$name: ${shoot(camera, session, reader, change)}")
        } finally {
            camera.close()
            reader.close()
            thread.quitSafely()
        }
        Unit
    }

    private fun number(name: String, usual: Int) = InstrumentationRegistry.getArguments().getString(name)?.toInt() ?: usual

    private suspend fun shoot(
        camera: CameraDevice,
        session: CameraCaptureSession,
        reader: ImageReader,
        change: CaptureRequest.Builder.() -> Unit,
    ): String {
        val image = CompletableDeferred<Image>()
        val result = CompletableDeferred<TotalCaptureResult>()
        reader.setOnImageAvailableListener({ image.complete(it.acquireNextImage()) }, handler)
        val request = camera.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE).apply {
            addTarget(reader.surface)
            set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_OFF)
            set(CaptureRequest.SENSOR_SENSITIVITY, number("iso", 6_400))
            set(CaptureRequest.SENSOR_EXPOSURE_TIME, number("shutterUs", 66_666) * 1_000L)
            change()
        }
        session.capture(request.build(), object : CameraCaptureSession.CaptureCallback() {
            override fun onCaptureCompleted(session: CameraCaptureSession, request: CaptureRequest, total: TotalCaptureResult) {
                result.complete(total)
            }
        }, handler)
        return withTimeout(10_000) {
            val curve = result.await()[CaptureResult.TONEMAP_CURVE]
            val last = curve?.let { it.getPoint(TonemapCurve.CHANNEL_GREEN, it.getPointCount(TonemapCurve.CHANNEL_GREEN) - 1) }
            "${brightness(image.await())}, reported curve ends at $last"
        }
    }

    private fun brightness(image: Image): String = image.use {
        val plane = image.planes[0]
        val counts = IntArray(256)
        for (y in 0 until image.height step 4) for (x in 0 until image.width step 4) {
            counts[plane.buffer.get(y * plane.rowStride + x * plane.pixelStride).toInt() and 0xFF]++
        }
        val total = counts.sum()
        val mean = counts.withIndex().sumOf { (value, count) -> value.toDouble() * count } / total
        "mean %.1f, black %d %%".format(mean, counts[0] * 100L / total)
    }
}
