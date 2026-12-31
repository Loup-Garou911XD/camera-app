// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.core.camera

import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.hardware.camera2.params.TonemapCurve
import android.location.Location
import android.media.Image
import android.os.ParcelFileDescriptor
import android.view.Surface
import io.github.loupgarou911xd.camera.core.settings.PixelSize
import io.github.loupgarou911xd.camera.core.settings.RawChoice
import io.github.loupgarou911xd.camera.core.settings.StillFormat
import io.github.loupgarou911xd.camera.core.settings.VideoProfile
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow

/** The only way the app talks to a camera. One camera is open at a time and calls run in order. */
interface CameraEngine {
    val state: StateFlow<EngineState>
    val lenses: StateFlow<List<LensCapabilities>>

    /** The size the preview surface must have. Resize the surface, then pass it to [attachPreview]. */
    val previewSize: StateFlow<PixelSize?>

    /** Recordings that ended without [stopRecording], for example because another app took the camera. */
    val recordingEnded: SharedFlow<RecordingResult>

    /** Whether the analyzer receives frames. False if the camera refused them next to its other outputs. */
    val liveFrames: StateFlow<Boolean>

    /** Whether photos come uncompressed, as a session for merging asks for. */
    val uncompressed: StateFlow<Boolean>

    /** Updated a few times a second while the camera is open. */
    val readings: StateFlow<CameraReadings?>

    /** Failure names only, for the device report. */
    val recentErrors: List<String>

    /**
     * Opens or reconfigures the camera for [owner], usually a screen. Failures appear in [state] instead of
     * being thrown. A photo that is being taken is finished first.
     */
    suspend fun open(config: SessionConfig, owner: Any? = null)

    /** The engine waits until the target has the requested size. */
    fun attachPreview(target: PreviewTarget)

    /** Call when the surface is gone. Does nothing if another target has been attached since. */
    fun detachPreview(target: PreviewTarget)

    /** Receives frames in scan mode, and in photo modes if the session asks for live frames. The engine closes each image when the call returns. */
    fun setAnalyzer(analyzer: (Image) -> Unit)

    /** Does nothing if another analyzer has been set since. */
    fun removeAnalyzer(analyzer: (Image) -> Unit)

    fun update(controls: CaptureControls)

    /** Takes one photo. The caller must close the result. */
    @Throws(EngineException::class)
    suspend fun capture(request: StillRequest): CapturedFrame

    /**
     * Takes one photo directly after the other until the collector stops, which gives up the exposure in
     * progress. The preview pauses meanwhile. The collector must close every frame. Ends with an
     * [EngineException] if the camera is closed or lost.
     */
    fun captureContinuously(request: StillRequest): Flow<CapturedFrame>

    @Throws(EngineException::class)
    suspend fun startRecording(target: RecordingTarget)

    suspend fun pauseRecording()

    suspend fun resumeRecording()

    suspend fun stopRecording(): RecordingResult

    /**
     * Finishes a photo that is being taken, then closes the camera. Android starts a new screen before it
     * stops the old one, so this does nothing if somebody other than [owner] has opened the camera since.
     * Without an [owner] it always closes.
     */
    suspend fun close(owner: Any? = null)
}

data class PreviewTarget(val surface: Surface, val size: PixelSize)

sealed interface EngineState {
    data object Closed : EngineState
    data object Opening : EngineState
    data object Previewing : EngineState
    data class Recording(val paused: Boolean) : EngineState
    data class Failed(val reason: FailureReason) : EngineState
}

enum class FailureReason { IN_USE, DISCONNECTED, DISABLED, SESSION_REFUSED, DEVICE_ERROR, NO_PERMISSION }

/** [reason] is null when the engine was simply not ready for the call. */
class EngineException(val reason: FailureReason?) : Exception(reason?.name ?: "Camera is not ready")

data class SessionConfig(
    val lens: LensId,
    val mode: CaptureMode,
    val format: StillFormat,
    val video: VideoProfile?,
    val stabilize: Boolean = true,
    /** Only used in Pro mode, on lenses that have it. */
    val raw: RawChoice = RawChoice.OFF,
    val liveFrames: Boolean = false,
    /** Photos then come uncompressed, whatever the format. Only used in Photo mode, on lenses that can do it. */
    val forMerging: Boolean = false,
)

enum class FlashMode { OFF, AUTO, ON, TORCH }

/** A position in the upright preview, from 0 to 1 on both axes. */
data class FocusPoint(val x: Float, val y: Float)

data class CaptureControls(
    val zoom: Float = 1f,
    val flash: FlashMode = FlashMode.OFF,
    val focus: FocusPoint? = null,
    val evIndex: Int = 0,
    val manual: ManualControls = ManualControls(),
)

/**
 * [deviceRotation] is in degrees clockwise: 0, 90, 180 or 270. [manual] replaces the current manual controls
 * for this photo only. With [plain], the camera smooths and sharpens as little as it can and uses a simple curve
 * for brightness, which [CapturedFrame.curve] tells.
 */
data class StillRequest(val deviceRotation: Int, val manual: ManualControls? = null, val plain: Boolean = false)

sealed interface ImageData : AutoCloseable {
    class Jpeg(val bytes: ByteArray) : ImageData {
        override fun close() = Unit
    }

    class Yuv(val image: Image, private val onClose: () -> Unit) : ImageData {
        private val closed = AtomicBoolean()

        override fun close() {
            if (!closed.getAndSet(true)) onClose()
        }
    }
}

/** The sensor's own data, with what is needed to make sense of it. */
class RawPicture(
    val image: Image,
    val characteristics: CameraCharacteristics,
    val result: TotalCaptureResult,
    private val onClose: () -> Unit,
) : AutoCloseable {
    private val closed = AtomicBoolean()

    override fun close() {
        if (!closed.getAndSet(true)) onClose()
    }
}

/**
 * One shot with the exact settings the sensor used for it. At least one of [photo] and [raw] is there; the
 * other is null if it was not asked for or if the camera lost it. They may be closed separately.
 */
class CapturedFrame(
    val photo: ImageData?,
    val raw: RawPicture?,
    val rotationDegrees: Int,
    val mirrored: Boolean,
    val result: TotalCaptureResult?,
    /** When the exposure began, on a clock that only serves to compare frames. */
    val startedNs: Long? = result?.get(CaptureResult.SENSOR_TIMESTAMP),
    val exposureNs: Long? = result?.get(CaptureResult.SENSOR_EXPOSURE_TIME),
    /**
     * How light became brightness: pairs of both from 0 to 1, one after the other. Null if the camera used a
     * curve of its own, which it does not tell.
     */
    val curve: FloatArray? = result?.requestedCurve(),
) : AutoCloseable {
    override fun close() {
        photo?.close()
        raw?.close()
    }
}

data class RecordingTarget(
    val file: ParcelFileDescriptor,
    val deviceRotation: Int,
    val withAudio: Boolean,
    val location: Location?,
)

enum class StopCause { USER, NO_SPACE, INTERRUPTED }

data class RecordingResult(val durationMs: Long, val cause: StopCause, val hasContent: Boolean)

private fun TotalCaptureResult.requestedCurve(): FloatArray? {
    if (this[CaptureResult.TONEMAP_MODE] != CaptureResult.TONEMAP_MODE_CONTRAST_CURVE) return null
    val curve = this[CaptureResult.TONEMAP_CURVE] ?: return null
    val points = FloatArray(curve.getPointCount(TonemapCurve.CHANNEL_GREEN) * TonemapCurve.POINT_SIZE)
    curve.copyColorCurve(TonemapCurve.CHANNEL_GREEN, points, 0)
    return points
}
