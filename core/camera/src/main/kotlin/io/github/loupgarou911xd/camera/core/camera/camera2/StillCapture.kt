// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.core.camera.camera2

import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CaptureFailure
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.media.Image
import android.media.ImageReader
import android.os.Handler
import io.github.loupgarou911xd.camera.core.camera.EngineException
import io.github.loupgarou911xd.camera.core.camera.FailureReason
import io.github.loupgarou911xd.camera.core.settings.PixelSize
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ClosedReceiveChannelException
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Takes photos and pairs each one with its own capture result. Images stay readable after [close]
 * until they are released, because a photo may still be saving when the camera switches.
 */
internal class StillCapture(size: PixelSize, format: Int, private val handler: Handler) {
    private val reader = ImageReader.newInstance(size.width, size.height, format, MAX_IMAGES)
    private val arrived = Channel<Image>(Channel.UNLIMITED)
    private var pending: CompletableDeferred<TotalCaptureResult>? = null
    private var closed = false

    /** Images handed out by the reader and not yet released. */
    @Volatile
    var openImages = 0
        private set

    val surface get() = reader.surface

    init {
        reader.setOnImageAvailableListener({ receiveImage() }, handler)
    }

    @Synchronized
    private fun receiveImage() {
        if (closed) return
        val image = reader.acquireNextImage() ?: return
        openImages++
        arrived.trySend(image)
    }

    /** The caller must pass the image to [release]. */
    suspend fun take(
        session: CameraCaptureSession,
        request: CaptureRequest,
        exposureMs: Long = 0,
    ): Pair<Image, TotalCaptureResult> =
        withTimeoutOrNull(exposureMs + TIMEOUT_MS) {
            val waiting = CompletableDeferred<TotalCaptureResult>()
            pending = waiting
            session.capture(request, Callback(waiting), handler)
            val result = waiting.await()
            imageFor(result[CaptureResult.SENSOR_TIMESTAMP]) to result
        } ?: throw EngineException(FailureReason.DEVICE_ERROR)

    private suspend fun imageFor(timestamp: Long?): Image {
        while (true) {
            val image = try {
                arrived.receive()
            } catch (_: ClosedReceiveChannelException) {
                throw EngineException(reason = null)
            }
            if (image.timestamp == timestamp) return image
            // Left over from a photo that timed out.
            release(image)
        }
    }

    @Synchronized
    fun release(image: Image) {
        image.close()
        openImages--
        if (closed && openImages == 0) reader.close()
    }

    fun close() {
        pending?.completeExceptionally(EngineException(reason = null))
        arrived.close()
        while (true) release(arrived.tryReceive().getOrNull() ?: break)
        synchronized(this) {
            if (closed) return
            closed = true
            if (openImages == 0) reader.close()
        }
    }

    private class Callback(private val waiting: CompletableDeferred<TotalCaptureResult>) :
        CameraCaptureSession.CaptureCallback() {
        override fun onCaptureCompleted(
            session: CameraCaptureSession,
            request: CaptureRequest,
            result: TotalCaptureResult,
        ) {
            waiting.complete(result)
        }

        override fun onCaptureFailed(
            session: CameraCaptureSession,
            request: CaptureRequest,
            failure: CaptureFailure,
        ) {
            waiting.completeExceptionally(EngineException(FailureReason.DEVICE_ERROR))
        }
    }

    private companion object {
        // Three photos may be saving while a fourth is taken.
        const val MAX_IMAGES = 4
        const val TIMEOUT_MS = 10_000L
    }
}
