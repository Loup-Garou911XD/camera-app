// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.core.camera

import android.media.Image
import io.github.loupgarou911xd.camera.core.settings.PixelSize
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.yield

/** An in-memory engine that follows the same state rules as the real one. */
class FakeCameraEngine(lenses: List<LensCapabilities>) : CameraEngine {
    override val state = MutableStateFlow<EngineState>(EngineState.Closed)
    override val lenses = MutableStateFlow(lenses)
    override val previewSize = MutableStateFlow<PixelSize?>(null)
    override val recordingEnded = MutableSharedFlow<RecordingResult>(extraBufferCapacity = 1)
    override val recentErrors = mutableListOf<String>()

    var captures = 0
        private set
    var controls = CaptureControls()
        private set
    var config: SessionConfig? = null
        private set

    /** What the latest recording was asked to do. */
    var recording: RecordingTarget? = null
        private set

    private var nextFailure: FailureReason? = null
    private var nextRecordingFailure: FailureReason? = null

    fun failNext(reason: FailureReason) {
        nextFailure = reason
    }

    fun failNextRecording(reason: FailureReason) {
        nextRecordingFailure = reason
    }

    suspend fun interruptRecording(cause: StopCause = StopCause.INTERRUPTED) {
        check(state.value is EngineState.Recording) { "Not recording" }
        state.value = EngineState.Previewing
        recordingEnded.emit(RecordingResult(durationMs = 1_000, cause = cause, hasContent = true))
    }

    override suspend fun open(config: SessionConfig) {
        this.config = config
        state.value = EngineState.Opening
        yield()
        val failure = nextFailure
        nextFailure = null
        if (failure != null) recentErrors += failure.name
        state.value = failure?.let { EngineState.Failed(it) } ?: EngineState.Previewing
    }

    override fun attachPreview(target: PreviewTarget?) = Unit

    override fun setAnalyzer(analyzer: ((Image) -> Unit)?) = Unit

    override fun update(controls: CaptureControls) {
        this.controls = controls
    }

    override suspend fun capture(request: StillRequest): CapturedFrame {
        requirePreview()
        captures++
        return CapturedFrame(ImageData.Jpeg(ByteArray(0)), request.deviceRotation, mirrored = false, result = null)
    }

    override suspend fun startRecording(target: RecordingTarget) {
        requirePreview()
        yield()
        nextRecordingFailure?.let {
            nextRecordingFailure = null
            throw EngineException(it)
        }
        recording = target
        beginRecording()
    }

    /** Starts recording without a file, for tests that cannot create one. */
    fun beginRecording() {
        requirePreview()
        state.value = EngineState.Recording(paused = false)
    }

    override suspend fun pauseRecording() = setPaused(true)

    override suspend fun resumeRecording() = setPaused(false)

    override suspend fun stopRecording(): RecordingResult {
        check(state.value is EngineState.Recording) { "Not recording" }
        state.value = EngineState.Previewing
        return RecordingResult(durationMs = 1_000, cause = StopCause.USER, hasContent = true)
    }

    override suspend fun close() {
        if (state.value is EngineState.Recording) interruptRecording()
        state.value = EngineState.Closed
    }

    private fun setPaused(paused: Boolean) {
        check(state.value is EngineState.Recording) { "Not recording" }
        state.value = EngineState.Recording(paused)
    }

    private fun requirePreview() {
        if (state.value != EngineState.Previewing) throw EngineException(reason = null)
    }
}
