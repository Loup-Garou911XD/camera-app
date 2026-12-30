// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.core.camera

import android.hardware.camera2.TotalCaptureResult
import android.location.Location
import android.media.Image
import android.os.ParcelFileDescriptor
import android.view.Surface
import io.github.loupgarou911xd.camera.core.settings.PixelSize
import io.github.loupgarou911xd.camera.core.settings.StillFormat
import io.github.loupgarou911xd.camera.core.settings.VideoProfile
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

    /** Failure names only, for the device report. */
    val recentErrors: List<String>

    /** Opens or reconfigures the camera. Failures appear in [state] instead of being thrown. */
    suspend fun open(config: SessionConfig)

    /** Null means the surface is gone. The engine waits until the target has the requested size. */
    fun attachPreview(target: PreviewTarget?)

    /** Receives frames in scan mode. The engine closes each image when the call returns. */
    fun setAnalyzer(analyzer: ((Image) -> Unit)?)

    fun update(controls: CaptureControls)

    /** Takes one photo. The caller must close the result. */
    @Throws(EngineException::class)
    suspend fun capture(request: StillRequest): CapturedFrame

    @Throws(EngineException::class)
    suspend fun startRecording(target: RecordingTarget)

    suspend fun pauseRecording()

    suspend fun resumeRecording()

    suspend fun stopRecording(): RecordingResult

    suspend fun close()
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
)

enum class FlashMode { OFF, AUTO, ON, TORCH }

/** A position in the upright preview, from 0 to 1 on both axes. */
data class FocusPoint(val x: Float, val y: Float)

data class CaptureControls(
    val zoom: Float = 1f,
    val flash: FlashMode = FlashMode.OFF,
    val focus: FocusPoint? = null,
    val evIndex: Int = 0,
)

/** [deviceRotation] is in degrees clockwise: 0, 90, 180 or 270. */
data class StillRequest(val deviceRotation: Int)

sealed interface ImageData {
    class Jpeg(val bytes: ByteArray) : ImageData
    class Yuv(val image: Image) : ImageData
}

/** One photo with the exact settings the sensor used for it. */
class CapturedFrame(
    val image: ImageData,
    val rotationDegrees: Int,
    val mirrored: Boolean,
    val result: TotalCaptureResult?,
    private val onClose: () -> Unit = {},
) : AutoCloseable {
    override fun close() = onClose()
}

data class RecordingTarget(
    val file: ParcelFileDescriptor,
    val deviceRotation: Int,
    val withAudio: Boolean,
    val location: Location?,
)

enum class StopCause { USER, NO_SPACE, INTERRUPTED }

data class RecordingResult(val durationMs: Long, val cause: StopCause, val hasContent: Boolean)
