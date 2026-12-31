// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.core.camera

import android.media.Image
import io.github.loupgarou911xd.camera.core.settings.PixelSize
import io.github.loupgarou911xd.camera.core.settings.RawChoice
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.yield

/** An in-memory engine that follows the same state rules as the real one. */
class FakeCameraEngine(lenses: List<LensCapabilities>) : CameraEngine {
    override val state = MutableStateFlow<EngineState>(EngineState.Closed)
    override val lenses = MutableStateFlow(lenses)
    override val previewSize = MutableStateFlow<PixelSize?>(null)
    override val recordingEnded = MutableSharedFlow<RecordingResult>(extraBufferCapacity = 1)
    override val liveFrames = MutableStateFlow(false)
    override val uncompressed = MutableStateFlow(false)
    override val readings = MutableStateFlow<CameraReadings?>(null)
    override val recentErrors = mutableListOf<String>()

    /** Every photo that was asked for, oldest first. */
    val requests = mutableListOf<StillRequest>()

    var captures = 0
        private set
    var controls = CaptureControls()
        private set
    var config: SessionConfig? = null
        private set

    /** What the latest recording was asked to do. */
    var recording: RecordingTarget? = null
        private set

    var preview: PreviewTarget? = null
        private set
    var analyzer: ((Image) -> Unit)? = null
        private set

    /** When set, photos are not ready until this completes. */
    var exposure: CompletableDeferred<Unit>? = null

    /** When set, the camera is not open until this completes. */
    var opening: CompletableDeferred<Unit>? = null

    /** Like a camera that cannot deliver live frames next to its other outputs. */
    var refusesLiveFrames = false

    /** Like a camera that delivers only JPEG next to its other outputs. */
    var refusesMerging = false

    /** When set, makes the photos, or fails to. */
    var photo: (suspend (StillRequest) -> CapturedFrame)? = null

    private var owner: Any? = null
    private var sessions = 0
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

    override suspend fun open(config: SessionConfig, owner: Any?, controls: CaptureControls?) {
        this.owner = owner
        controls?.let { update(it, owner) }
        sessions++
        this.config = config
        state.value = EngineState.Opening
        opening?.await() ?: yield()
        val failure = nextFailure
        nextFailure = null
        if (failure != null) recentErrors += failure.name
        uncompressed.value = failure == null && !refusesMerging && (config.forMerging || config.mode == CaptureMode.PANORAMA)
        liveFrames.value = failure == null && config.liveFrames && !refusesLiveFrames
        state.value = failure?.let { EngineState.Failed(it) } ?: EngineState.Previewing
    }

    override fun attachPreview(target: PreviewTarget) {
        preview = target
    }

    override fun detachPreview(target: PreviewTarget) {
        if (preview === target) preview = null
    }

    override fun setAnalyzer(analyzer: (Image) -> Unit) {
        this.analyzer = analyzer
    }

    override fun removeAnalyzer(analyzer: (Image) -> Unit) {
        if (this.analyzer === analyzer) this.analyzer = null
    }

    override fun update(controls: CaptureControls, owner: Any?) {
        if (owner != null && owner !== this.owner) return
        this.controls = controls
    }

    override suspend fun capture(request: StillRequest): CapturedFrame {
        requirePreview()
        captures++
        requests += request
        val session = sessions
        exposure?.await()
        val made = photo?.invoke(request)
        // Like the real camera, which drops a photo when its session is replaced.
        if (session != sessions) {
            made?.close()
            throw EngineException(reason = null)
        }
        return made ?: CapturedFrame(
            photo = if (config?.raw == RawChoice.ONLY) null else ImageData.Jpeg(ByteArray(0)),
            raw = null,
            request.deviceRotation,
            mirrored = false,
            result = null,
        )
    }

    /** What focus and exposure arrive at, if that differs from [readings]. */
    var settled: CameraReadings? = null

    /** When set, focus and exposure do not come to rest until this completes. */
    var settling: CompletableDeferred<Unit>? = null

    override suspend fun settle(): CameraReadings? {
        requirePreview()
        settling?.await()
        return settled ?: readings.value
    }

    private var series: Channel<CapturedFrame>? = null

    /** What the running series was asked to do, or null if there is none. */
    var seriesRequest: StillRequest? = null
        private set

    override fun captureContinuously(request: StillRequest): Flow<CapturedFrame> = flow {
        requirePreview()
        val frames = Channel<CapturedFrame>(Channel.UNLIMITED)
        series = frames
        seriesRequest = request
        try {
            for (frame in frames) emit(frame)
        } finally {
            series = null
            seriesRequest = null
        }
    }

    fun emitFrame(frame: CapturedFrame = CapturedFrame(ImageData.Jpeg(ByteArray(0)), null, 0, mirrored = false, result = null)) {
        checkNotNull(series) { "No series is running" }.trySend(frame)
    }

    fun interruptSeries(reason: FailureReason?) {
        checkNotNull(series) { "No series is running" }.close(EngineException(reason))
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

    override suspend fun close(owner: Any?) {
        if (owner != null && owner !== this.owner) return
        if (state.value is EngineState.Recording) interruptRecording()
        sessions++
        series?.close(EngineException(reason = null))
        liveFrames.value = false
        uncompressed.value = false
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
