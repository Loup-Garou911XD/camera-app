// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.core.camera.camera2

import android.graphics.ImageFormat
import android.hardware.camera2.CameraAccessException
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
import io.github.loupgarou911xd.camera.core.camera.StreamPlan
import io.github.loupgarou911xd.camera.core.settings.PixelSize
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ClosedReceiveChannelException
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Takes photos, RAW pictures or both at once, and pairs them with their capture result. Pictures stay
 * readable after [close] until they are released, because they may still be saving when the camera switches.
 */
internal class StillCapture private constructor(
    private val photo: Output?,
    private val raw: Output?,
    private val handler: Handler,
) {
    /** At least one picture is there. The caller must pass each to [release]. */
    class Shot(val photo: Image?, val raw: Image?, val result: TotalCaptureResult)

    private var pending: CompletableDeferred<TotalCaptureResult>? = null
    private var closed = false

    /** RAW pictures are too large to keep more than a few in memory. */
    private val roomForRaw = Semaphore(MAX_RAW)

    val surfaces = listOfNotNull(photo?.surface, raw?.surface)

    /** Pictures handed out by the camera and not yet released. */
    val openImages get() = (photo?.openImages ?: 0) + (raw?.openImages ?: 0)

    /** Waits until there is room for another RAW picture, if the shot includes one. */
    suspend fun take(session: CameraCaptureSession, request: CaptureRequest, exposureMs: Long = 0): Shot {
        if (raw != null) roomForRaw.acquire()
        var shot: Shot? = null
        try {
            if (closed) throw EngineException(reason = null)
            startOutputs()
            val waiting = CompletableDeferred<TotalCaptureResult>()
            pending = waiting
            session.capture(request, Callback(waiting), handler)
            val result = withTimeoutOrNull(exposureMs + TIMEOUT_MS) { waiting.await() }
                ?: throw EngineException(FailureReason.DEVICE_ERROR)
            return collect(result).also { shot = it }
        } finally {
            if (raw != null && shot?.raw == null) roomForRaw.release()
        }
    }

    /** Exposes without a break until [stop]. Use it only from the camera thread, like everything here. */
    inner class Series(
        private val session: CameraCaptureSession,
        private val request: CaptureRequest,
        private val exposureMs: Long,
    ) {
        private val results = Channel<TotalCaptureResult>(Channel.UNLIMITED)
        private val idle = CompletableDeferred<Unit>()
        private var inFlight = 0
        private var stopped = false

        /** Keeps the next exposure waiting in the camera, unless too many pictures are still in use. */
        private fun queueMore() {
            while (!stopped && inFlight < QUEUED && (photo?.openImages ?: 0) + inFlight < MAX_PHOTOS) {
                if (raw != null && !roomForRaw.tryAcquire()) return
                inFlight++
                session.capture(request, callback, handler)
            }
        }

        suspend fun next(): Shot {
            if (closed) throw EngineException(reason = null)
            startOutputs()
            queueMore()
            if (inFlight == 0 && raw != null) {
                // Earlier RAW pictures are still being saved.
                roomForRaw.acquire()
                roomForRaw.release()
                queueMore()
            }
            // One exposure may have only just begun when this one is asked for.
            val result = withTimeoutOrNull(QUEUED * exposureMs + TIMEOUT_MS) { results.receive() }
                ?: throw EngineException(FailureReason.DEVICE_ERROR)
            var shot: Shot? = null
            try {
                return collect(result).also { shot = it }
            } finally {
                if (raw != null && shot?.raw == null) roomForRaw.release()
            }
        }

        /** Gives up the exposure in progress, and everything that was not asked for with [next]. */
        suspend fun stop() {
            if (stopped) return
            interrupt()
            withTimeoutOrNull(ABORT_TIMEOUT_MS) { idle.await() }
            while (results.tryReceive().isSuccess) if (raw != null) roomForRaw.release()
            photo?.discard()
            raw?.discard()
        }

        /** Like [stop], but does not wait. [next] fails from now on. */
        fun interrupt() {
            stopped = true
            results.close(EngineException(reason = null))
            if (inFlight == 0) idle.complete(Unit)
            try {
                session.abortCaptures()
            } catch (_: CameraAccessException) {
                // The device is gone, and its exposures with it.
            } catch (_: IllegalStateException) {
                // The session is closed already.
            }
        }

        private fun ended() {
            inFlight--
            if (stopped && inFlight == 0) idle.complete(Unit)
        }

        private val callback = object : CameraCaptureSession.CaptureCallback() {
            override fun onCaptureCompleted(
                session: CameraCaptureSession,
                request: CaptureRequest,
                result: TotalCaptureResult,
            ) {
                ended()
                if (!results.trySend(result).isSuccess && raw != null) roomForRaw.release()
                tryToQueueMore()
            }

            override fun onCaptureFailed(
                session: CameraCaptureSession,
                request: CaptureRequest,
                failure: CaptureFailure,
            ) {
                ended()
                if (raw != null) roomForRaw.release()
                results.close(EngineException(FailureReason.DEVICE_ERROR))
            }
        }

        private fun tryToQueueMore() {
            try {
                queueMore()
            } catch (_: CameraAccessException) {
                results.close(EngineException(FailureReason.DEVICE_ERROR))
            } catch (_: IllegalStateException) {
                results.close(EngineException(reason = null))
            }
        }
    }

    private fun startOutputs() {
        photo?.isDiscarding = false
        raw?.isDiscarding = false
    }

    /** If only one of two pictures arrives, that one is better than nothing. */
    private suspend fun collect(result: TotalCaptureResult): Shot {
        val timestamp = result[CaptureResult.SENSOR_TIMESTAMP] ?: throw EngineException(FailureReason.DEVICE_ERROR)
        val first = photo?.pictureFrom(timestamp)
        var complete = false
        try {
            val second = raw?.pictureFrom(timestamp)
            if (first == null && second == null) {
                throw EngineException(if (closed) null else FailureReason.DEVICE_ERROR)
            }
            complete = true
            return Shot(first, second, result)
        } finally {
            if (!complete) first?.let { photo?.release(it) }
        }
    }

    fun release(image: Image) {
        if (image.format == ImageFormat.RAW_SENSOR) {
            raw?.release(image)
            roomForRaw.release()
        } else {
            photo?.release(image)
        }
    }

    fun close() {
        closed = true
        pending?.completeExceptionally(EngineException(reason = null))
        photo?.close()
        raw?.close()
    }

    private class Output(size: PixelSize, format: Int, maxImages: Int, handler: Handler) {
        private val reader = ImageReader.newInstance(size.width, size.height, format, maxImages)
        private val arrived = Channel<Image>(Channel.UNLIMITED)
        private var next: Image? = null
        private var closed = false

        /** While true, pictures are thrown away as they arrive, because nobody will ask for them. */
        @Volatile
        var isDiscarding = false

        @Volatile
        var openImages = 0
            private set

        val surface get() = reader.surface

        init {
            reader.setOnImageAvailableListener({ receive() }, handler)
        }

        @Synchronized
        private fun receive() {
            if (closed) return
            val image = reader.acquireNextImage() ?: return
            if (isDiscarding) return image.close()
            openImages++
            arrived.trySend(image)
        }

        /** Null if the camera lost it, which shows when a later picture arrives or nothing comes at all. */
        suspend fun pictureFrom(timestamp: Long): Image? = withTimeoutOrNull(TIMEOUT_MS) {
            while (true) {
                val image = next ?: try {
                    arrived.receive()
                } catch (_: ClosedReceiveChannelException) {
                    return@withTimeoutOrNull null
                }
                next = null
                if (image.timestamp == timestamp) return@withTimeoutOrNull image
                if (image.timestamp > timestamp) {
                    next = image
                    return@withTimeoutOrNull null
                }
                // Left over from a photo that timed out.
                release(image)
            }
            @Suppress("UNREACHABLE_CODE")
            null
        }

        @Synchronized
        fun release(image: Image) {
            image.close()
            openImages--
            if (closed && openImages == 0) reader.close()
        }

        fun discard() {
            isDiscarding = true
            next?.let(::release)
            next = null
            while (true) release(arrived.tryReceive().getOrNull() ?: break)
        }

        fun close() {
            arrived.close()
            discard()
            synchronized(this) {
                if (closed) return
                closed = true
                if (openImages == 0) reader.close()
            }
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

    companion object {
        // Three photos may be saving while a fourth is taken.
        private const val MAX_PHOTOS = 4
        private const val MAX_RAW = 2
        private const val QUEUED = 2
        private const val TIMEOUT_MS = 10_000L
        private const val ABORT_TIMEOUT_MS = 2_000L

        /** Null if [plan] takes no pictures. */
        fun of(plan: StreamPlan, handler: Handler): StillCapture? {
            if (plan.still == null && plan.raw == null) return null
            val format = if (plan.stillIsYuv) ImageFormat.YUV_420_888 else ImageFormat.JPEG
            return StillCapture(
                plan.still?.let { Output(it, format, MAX_PHOTOS, handler) },
                // One more than may be in use, for a picture that arrives after its shot was given up.
                plan.raw?.let { Output(it, ImageFormat.RAW_SENSOR, MAX_RAW + 1, handler) },
                handler,
            )
        }
    }
}
