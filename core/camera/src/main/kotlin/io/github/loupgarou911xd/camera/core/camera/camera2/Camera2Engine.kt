// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.core.camera.camera2

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.ImageFormat
import android.graphics.Rect
import android.hardware.camera2.CameraAccessException
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.hardware.camera2.params.ColorSpaceTransform
import android.hardware.camera2.params.MeteringRectangle
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.RggbChannelVector
import android.hardware.camera2.params.SessionConfiguration
import android.media.Image
import android.media.ImageReader
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Log
import android.util.Rational
import android.util.Size
import android.view.Surface
import io.github.loupgarou911xd.camera.core.camera.Area
import io.github.loupgarou911xd.camera.core.camera.CameraEngine
import io.github.loupgarou911xd.camera.core.camera.CameraReadings
import io.github.loupgarou911xd.camera.core.camera.CaptureControls
import io.github.loupgarou911xd.camera.core.camera.CaptureMode
import io.github.loupgarou911xd.camera.core.camera.CaptureSequence
import io.github.loupgarou911xd.camera.core.camera.CapturedFrame
import io.github.loupgarou911xd.camera.core.camera.DeviceInfo
import io.github.loupgarou911xd.camera.core.camera.EngineException
import io.github.loupgarou911xd.camera.core.camera.EngineState
import io.github.loupgarou911xd.camera.core.camera.Facing
import io.github.loupgarou911xd.camera.core.camera.FailureReason
import io.github.loupgarou911xd.camera.core.camera.FlashMode
import io.github.loupgarou911xd.camera.core.camera.FocusPoint
import io.github.loupgarou911xd.camera.core.camera.ImageData
import io.github.loupgarou911xd.camera.core.camera.LensCapabilities
import io.github.loupgarou911xd.camera.core.camera.LensId
import io.github.loupgarou911xd.camera.core.camera.ManualControls
import io.github.loupgarou911xd.camera.core.camera.PreviewTarget
import io.github.loupgarou911xd.camera.core.camera.QuirkRegistry
import io.github.loupgarou911xd.camera.core.camera.RawPicture
import io.github.loupgarou911xd.camera.core.camera.RecordingResult
import io.github.loupgarou911xd.camera.core.camera.RecordingTarget
import io.github.loupgarou911xd.camera.core.camera.SessionConfig
import io.github.loupgarou911xd.camera.core.camera.StillRequest
import io.github.loupgarou911xd.camera.core.camera.StopCause
import io.github.loupgarou911xd.camera.core.camera.StreamPlan
import io.github.loupgarou911xd.camera.core.camera.StreamPlanner
import io.github.loupgarou911xd.camera.core.camera.WhiteBalance
import io.github.loupgarou911xd.camera.core.camera.WhiteBalanceMath
import io.github.loupgarou911xd.camera.core.camera.effectiveIso
import io.github.loupgarou911xd.camera.core.camera.focusToSensor
import io.github.loupgarou911xd.camera.core.camera.hasLensArrived
import io.github.loupgarou911xd.camera.core.camera.lampsOf
import io.github.loupgarou911xd.camera.core.camera.limitedTo
import io.github.loupgarou911xd.camera.core.camera.meteringArea
import io.github.loupgarou911xd.camera.core.camera.outputRotation
import io.github.loupgarou911xd.camera.core.camera.previewExposure
import io.github.loupgarou911xd.camera.core.settings.PixelSize
import java.io.IOException
import kotlin.coroutines.resumeWithException
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.android.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The Camera2 implementation. All private state is touched only on [thread], and [mutex] keeps
 * opening, reconfiguring and closing from overlapping while they wait for the camera service.
 */
class Camera2Engine(private val context: Context, private val quirks: QuirkRegistry) : CameraEngine {
    private val manager = context.getSystemService(CameraManager::class.java)
    private val deviceInfo = DeviceInfo(Build.MANUFACTURER, Build.MODEL, Build.VERSION.SDK_INT)

    private val thread = HandlerThread("camera").apply { start() }
    private val handler = Handler(thread.looper)
    private val dispatcher = handler.asCoroutineDispatcher()
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val mutex = Mutex()

    private val _state = MutableStateFlow<EngineState>(EngineState.Closed)
    private val _lenses = MutableStateFlow<List<LensCapabilities>>(emptyList())
    private val _previewSize = MutableStateFlow<PixelSize?>(null)
    private val errors = ArrayDeque<String>()
    private val previewTarget = MutableStateFlow<PreviewTarget?>(null)
    private val _liveFrames = MutableStateFlow(false)
    private val _uncompressed = MutableStateFlow(false)
    private val _readings = MutableStateFlow<CameraReadings?>(null)
    private var nextReadingAt = 0L

    override val state = _state.asStateFlow()
    override val lenses = _lenses.asStateFlow()
    override val previewSize: StateFlow<PixelSize?> = _previewSize.asStateFlow()
    override val recordingEnded = MutableSharedFlow<RecordingResult>(extraBufferCapacity = 1)
    override val liveFrames = _liveFrames.asStateFlow()
    override val uncompressed = _uncompressed.asStateFlow()
    override val readings = _readings.asStateFlow()
    override val recentErrors: List<String> get() = synchronized(errors) { errors.toList() }

    private class OpenDevice(val device: CameraDevice, val closed: CompletableDeferred<Unit>)

    private class ActiveSession(
        val session: CameraCaptureSession,
        val lens: LensCapabilities,
        val config: SessionConfig,
        val preview: Surface,
        val previewSize: PixelSize,
        val still: StillCapture?,
        val analysis: ImageReader?,
        val recorder: VideoRecorder?,
    ) {
        val mode get() = config.mode
        val previewSurfaces = listOfNotNull(preview, analysis?.surface)

        /** The newest preview frame's result. */
        val latest = MutableStateFlow<TotalCaptureResult?>(null)

        /** The tapped point while it is held, or null during continuous focus. */
        var heldFocus: FocusPoint? = null
        var heldUntil = 0L
        var focusTimeout: Job? = null

        /** The lens does not tell that focus is locked, so waiting for it again would only cost time. */
        var hasSilentFocus = false

        /** While it runs, the preview must stay off: its frames would leave gaps in the series. */
        var series: StillCapture.Series? = null
    }

    private var wanted: SessionConfig? = null
    private var owner: Any? = null
    private var openJob: Job? = null
    private var reopenedAfterError = false
    private var open: OpenDevice? = null
    private var active: ActiveSession? = null
    private var controls = CaptureControls()
    private val oneStill = Mutex()

    @Volatile
    private var analyzer: ((Image) -> Unit)? = null

    @Volatile
    internal var deviceOpenCount = 0
        private set

    @Volatile
    internal var openCameraId: String? = null
        private set

    /** Lets tests make a step fail that a healthy camera always completes. */
    internal enum class Step { RELEASE_FOCUS, SHOW_RECORDING, CONFIGURE_OUTPUTS, START_SERIES, OPEN_DEVICE }

    @Volatile
    internal var beforeStep: (Step) -> Unit = {}

    /** Acts out a camera that Android takes away. */
    internal suspend fun loseCamera() = withContext(dispatcher) {
        open?.device?.let { onDeviceLost(it, FailureReason.DISCONNECTED) }
    }

    /** Lets tests act out a lens that does not tell its focus state, or tells another one. */
    @Volatile
    internal var changeFocusState: (Int?) -> Int? = { it }

    internal val previewResult: TotalCaptureResult? get() = active?.latest?.value

    internal val openStillImages: Int get() = active?.still?.openImages ?: 0

    private val availability = object : CameraManager.AvailabilityCallback() {
        override fun onCameraAvailable(cameraId: String) = cameraIsFree(cameraId)
    }

    internal fun cameraIsFree(cameraId: String) {
        val failed = _state.value as? EngineState.Failed ?: return
        val config = wanted ?: return
        // Android limits how many cameras are open at once, so any of them can be the one in the way.
        val mayWork = cameraId == config.lens.cameraId || failed.reason == FailureReason.IN_USE
        if (mayWork && failed.reason in RETRY_WHEN_FREE) startOpening(config)
    }

    init {
        scope.launch {
            _lenses.value = try {
                CapabilityReader(manager).readAll().map { quirks.apply(deviceInfo, it) }
            } catch (e: CameraAccessException) {
                recordError(reasonFor(e))
                emptyList()
            }
        }
        manager.registerAvailabilityCallback(availability, handler)
    }

    override suspend fun open(config: SessionConfig, owner: Any?, controls: CaptureControls?) {
        withContext(dispatcher) {
            reopenedAfterError = false
            this@Camera2Engine.owner = owner
            controls?.let { update(it, owner) }
            startOpening(config)
        }.join()
    }

    /** The newest request wins; an older one that is still waiting is dropped. */
    private fun startOpening(config: SessionConfig): Job {
        wanted = config
        openJob?.cancel()
        return scope.launch { mutex.withLock { openLocked(config) } }.also { openJob = it }
    }

    override fun attachPreview(target: PreviewTarget) {
        previewTarget.value = target
        scope.launch {
            // The camera may be opening with the surface of the screen before this one.
            openJob?.join()
            if (previewTarget.value !== target || _state.value != EngineState.Previewing) return@launch
            if (active?.preview !== target.surface) wanted?.let { startOpening(it) }
        }
    }

    override fun detachPreview(target: PreviewTarget) {
        if (!previewTarget.compareAndSet(target, null)) return
        scope.launch {
            if (openJob?.isActive == true) return@launch
            mutex.withLock {
                finishStill()
                if (previewTarget.value == null) closeSession()
            }
        }
    }

    /** Closing the session would lose a photo that is being taken. */
    private suspend fun finishStill() {
        active?.series?.interrupt()
        withTimeoutOrNull(STILL_GRACE_MS) { oneStill.withLock {} }
    }

    override fun setAnalyzer(analyzer: (Image) -> Unit) {
        this.analyzer = analyzer
    }

    override fun removeAnalyzer(analyzer: (Image) -> Unit) {
        if (this.analyzer === analyzer) this.analyzer = null
    }

    override fun update(controls: CaptureControls, owner: Any?) {
        scope.launch {
            if (owner != null && owner !== this@Camera2Engine.owner) return@launch
            val tapped = controls.focus !== this@Camera2Engine.controls.focus
            val wasLocked = active?.isFocusLocked == true
            this@Camera2Engine.controls = controls
            active?.let { current ->
                try {
                    when {
                        // Focus stays where it is, even if the tapped point is dropped meanwhile.
                        current.isFocusLocked -> {
                            startPreview(current)
                            if (!wasLocked) lockFocus(current)
                        }

                        wasLocked -> unlockFocus(current, controls.focus.takeIf { tapped })
                        tapped -> holdFocus(current, controls.focus)
                        else -> startPreview(current)
                    }
                } catch (_: CameraAccessException) {
                    // The device callback reports the loss.
                } catch (_: IllegalStateException) {
                    // The session is being replaced and will pick up the new controls.
                }
            }
        }
    }

    override suspend fun capture(request: StillRequest): CapturedFrame {
        var frame: CapturedFrame? = null
        try {
            return withContext(dispatcher) {
                oneStill.withLock { captureNow(request).also { frame = it } }
            }
        } catch (e: CancellationException) {
            frame?.close()
            throw e
        }
    }

    private suspend fun captureNow(request: StillRequest): CapturedFrame {
        val current = active
        val still = current?.still
        if (still == null || _state.value != EngineState.Previewing) throw EngineException(reason = null)
        val manual = manualFor(current, request.manual ?: controls.manual)
        try {
            prepareStill(current, manual)
            val exposureMs = (manual.exposure?.shutterNs ?: 0) / 1_000_000
            val shot = still.take(current.session, stillRequest(current, still, manual, request.plain), exposureMs)
            releaseFocusLock(current)
            val rotation = outputRotation(current.lens.sensorOrientation, request.deviceRotation, current.lens.facing)
            return frameOf(shot, current, still, rotation)
        } catch (e: CameraAccessException) {
            throw EngineException(reasonFor(e))
        } catch (e: CancellationException) {
            throw e
        } catch (_: IllegalStateException) {
            // The session was replaced while the photo was being prepared.
            throw EngineException(reason = null)
        }
    }

    override suspend fun settle(): CameraReadings? = withContext(dispatcher) {
        oneStill.withLock {
            val current = active
            if (current?.still == null || _state.value != EngineState.Previewing) throw EngineException(reason = null)
            try {
                prepareStill(current, manualFor(current, controls.manual), FlashMode.OFF)
                val result = withTimeoutOrNull(EXPOSURE_TIMEOUT_MS) {
                    current.latest.first { it != null && it[CaptureResult.CONTROL_AE_STATE] != CaptureResult.CONTROL_AE_STATE_SEARCHING }
                } ?: current.latest.value
                result?.let(::readingsOf)
            } catch (e: CameraAccessException) {
                throw EngineException(reasonFor(e))
            } catch (e: CancellationException) {
                throw e
            } catch (_: IllegalStateException) {
                throw EngineException(reason = null)
            }
        }
    }

    override fun captureContinuously(request: StillRequest): Flow<CapturedFrame> = flow {
        oneStill.withLock {
            var started: Pair<ActiveSession, StillCapture.Series>? = null
            try {
                // Cancelling halfway through would leave the preview off. If it comes at that moment, it shows
                // only after the block, so the series is remembered inside it.
                withContext(NonCancellable + dispatcher) { started = startSeries(request) }
                val (current, series) = started!!
                val rotation = outputRotation(current.lens.sensorOrientation, request.deviceRotation, current.lens.facing)
                while (true) emit(nextFrame(current, series, rotation))
            } finally {
                started?.let { (current, series) ->
                    withContext(NonCancellable + dispatcher) { endSeries(current, series) }
                }
            }
        }
    }

    private suspend fun startSeries(request: StillRequest): Pair<ActiveSession, StillCapture.Series> {
        val current = active
        val still = current?.still
        if (still == null || _state.value != EngineState.Previewing) throw EngineException(reason = null)
        val manual = manualFor(current, request.manual ?: controls.manual)
        try {
            beforeStep(Step.START_SERIES)
            prepareStill(current, manual)
            val exposureMs = (manual.exposure?.shutterNs ?: 0) / 1_000_000
            val series = still.Series(current.session, stillRequest(current, still, manual, request.plain), exposureMs)
            current.session.stopRepeating()
            current.series = series
            return current to series
        } catch (e: CameraAccessException) {
            throw EngineException(reasonFor(e))
        } catch (e: CancellationException) {
            throw e
        } catch (_: IllegalStateException) {
            throw EngineException(reason = null)
        }
    }

    private suspend fun nextFrame(current: ActiveSession, series: StillCapture.Series, rotation: Int): CapturedFrame {
        var frame: CapturedFrame? = null
        try {
            return withContext(dispatcher) {
                frameOf(series.next(), current, current.still!!, rotation).also { frame = it }
            }
        } catch (e: CameraAccessException) {
            throw EngineException(reasonFor(e))
        } catch (e: CancellationException) {
            frame?.close()
            throw e
        } catch (_: IllegalStateException) {
            throw EngineException(reason = null)
        }
    }

    private suspend fun endSeries(current: ActiveSession, series: StillCapture.Series) {
        series.stop()
        current.series = null
        if (active !== current) return
        releaseFocusLock(current)
        try {
            startPreview(current)
        } catch (_: CameraAccessException) {
            // The device callback reports the loss.
        } catch (_: IllegalStateException) {
            // The session is being replaced.
        }
    }

    private fun frameOf(shot: StillCapture.Shot, current: ActiveSession, still: StillCapture, rotation: Int): CapturedFrame {
        val raw = shot.raw?.let { image ->
            val info = manager.getCameraCharacteristics(current.lens.id.cameraId)
            RawPicture(image, info, shot.result) { still.release(image) }
        }
        val photo = shot.photo?.let { photoOf(it, still) }
        return CapturedFrame(photo, raw, rotation, mirrored = false, shot.result)
    }

    private fun photoOf(image: Image, still: StillCapture): ImageData {
        if (image.format != ImageFormat.JPEG) return ImageData.Yuv(image) { still.release(image) }
        return try {
            ImageData.Jpeg(image.planes[0].buffer.let { data -> ByteArray(data.remaining()).also { data.get(it) } })
        } finally {
            still.release(image)
        }
    }

    /** Focuses and measures the flash if needed, giving up on both after a short while. */
    private suspend fun prepareStill(
        current: ActiveSession,
        manual: ManualControls,
        flash: FlashMode = if (current.lens.hasFlash) controls.flash else FlashMode.OFF,
    ) {
        val canWaitForFocus = canFocus(current.lens, current.mode) && !current.hasSilentFocus
        val sequence = CaptureSequence(flash, canWaitForFocus, manual, current.isFocusLocked)
        val started = SystemClock.elapsedRealtime()
        var seen = -1L
        var framesAtRest = 0
        while (true) {
            val result = withTimeoutOrNull(FRAME_TIMEOUT_MS) {
                current.latest.first { it != null && it.frameNumber > seen }
            }
            if (active !== current) throw EngineException(reason = null)
            val af = changeFocusState(result?.get(CaptureResult.CONTROL_AF_STATE))
            val ae = result?.get(CaptureResult.CONTROL_AE_STATE)
            framesAtRest = if (result != null && isLensAtRest(result, manual)) framesAtRest + 1 else 0
            when (sequence.next(af, ae, SystemClock.elapsedRealtime() - started, lensArrived = framesAtRest >= 2)) {
                CaptureSequence.Action.SHOOT -> {
                    // The lock may have been taken off meanwhile.
                    if (sequence.hasGivenUpOnFocus && current.isFocusLocked) current.hasSilentFocus = true
                    return
                }

                CaptureSequence.Action.WAIT -> Unit
                CaptureSequence.Action.LOCK_FOCUS ->
                    trigger(current, CaptureRequest.CONTROL_AF_TRIGGER, CaptureRequest.CONTROL_AF_TRIGGER_START)

                CaptureSequence.Action.PRECAPTURE -> trigger(
                    current,
                    CaptureRequest.CONTROL_AE_PRECAPTURE_TRIGGER,
                    CaptureRequest.CONTROL_AE_PRECAPTURE_TRIGGER_START,
                )
            }
            result?.let { seen = it.frameNumber }
        }
    }

    private fun isLensAtRest(result: TotalCaptureResult, manual: ManualControls) = hasLensArrived(
        wanted = manual.focusDioptres,
        asked = result.request[CaptureRequest.LENS_FOCUS_DISTANCE],
        isAutomatic = result.request[CaptureRequest.CONTROL_AF_MODE] != CaptureRequest.CONTROL_AF_MODE_OFF,
        reported = result[CaptureResult.LENS_FOCUS_DISTANCE],
        isMoving = result[CaptureResult.LENS_STATE] == CaptureResult.LENS_STATE_MOVING,
    )

    /** Scanning and video stay automatic. */
    private fun manualFor(current: ActiveSession, wanted: ManualControls) =
        if (current.mode.takesPhotos) wanted.limitedTo(current.lens) else ManualControls()

    private fun stillRequest(
        current: ActiveSession,
        still: StillCapture,
        manual: ManualControls,
        plain: Boolean,
    ): CaptureRequest {
        val device = open?.device ?: throw EngineException(reason = null)
        return device.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE).apply {
            still.surfaces.forEach { addTarget(it) }
            applyControls(current, manual)
            if (plain) applyPlain(current)
            // The app turns the picture itself; cameras disagree on how they apply this.
            set(CaptureRequest.JPEG_ORIENTATION, 0)
            set(CaptureRequest.JPEG_QUALITY, JPEG_QUALITY)
            // A thumbnail would survive in the metadata of files saved as they are.
            set(CaptureRequest.JPEG_THUMBNAIL_SIZE, Size(0, 0))
        }.build()
    }

    /**
     * What the camera smooths or sharpens in one shot cannot be told from the scene when several are merged. Its
     * brightness curve stays as it is: the OnePlus 10R gives almost black pictures with a curve of our own.
     */
    private fun CaptureRequest.Builder.applyPlain(current: ActiveSession) {
        val info = manager.getCameraCharacteristics(current.lens.id.cameraId)
        val smoothing = info[CameraCharacteristics.NOISE_REDUCTION_AVAILABLE_NOISE_REDUCTION_MODES] ?: IntArray(0)
        PLAIN_SMOOTHING.firstOrNull { it in smoothing }?.let { set(CaptureRequest.NOISE_REDUCTION_MODE, it) }
        val sharpening = info[CameraCharacteristics.EDGE_AVAILABLE_EDGE_MODES] ?: IntArray(0)
        if (CaptureRequest.EDGE_MODE_OFF in sharpening) set(CaptureRequest.EDGE_MODE, CaptureRequest.EDGE_MODE_OFF)
    }

    /** Continuous focus stays locked after a photo unless it is told to move on. */
    private fun releaseFocusLock(current: ActiveSession) {
        try {
            beforeStep(Step.RELEASE_FOCUS)
            if (active !== current || current.heldFocus != null || current.isFocusLocked) return
            if (!canFocus(current.lens, current.mode)) return
            trigger(current, CaptureRequest.CONTROL_AF_TRIGGER, CaptureRequest.CONTROL_AF_TRIGGER_CANCEL)
        } catch (_: CameraAccessException) {
            // The photo is already there. The device callback reports the loss.
        } catch (_: IllegalStateException) {
            // The session is being replaced, which releases the focus too.
        }
    }

    /** Continuous focus then stays where it is. A tapped point has done so already, and would search again. */
    private fun lockFocus(current: ActiveSession) {
        val isTapped = current.heldFocus != null && current.lens.canMeterFocus
        if (isTapped || !canFocus(current.lens, current.mode)) return
        trigger(current, CaptureRequest.CONTROL_AF_TRIGGER, CaptureRequest.CONTROL_AF_TRIGGER_START)
    }

    /** Goes back to continuous focus, or to a [point] that was tapped at the same time. */
    private fun unlockFocus(current: ActiveSession, point: FocusPoint?) {
        current.hasSilentFocus = false
        holdFocus(current, point)
        if (point == null) releaseFocusLock(current)
    }

    /** Triggers belong in a single frame, not in the repeating preview. */
    private fun trigger(current: ActiveSession, key: CaptureRequest.Key<Int>, value: Int) {
        if (current.series != null) return
        val request = previewRequest(current) ?: return
        request.set(key, value)
        current.session.capture(request.build(), null, handler)
    }

    /** A tapped point whose session was closed before its time was up. */
    private class HeldFocus(val point: FocusPoint, val lens: LensId, val until: Long)

    private var interruptedFocus: HeldFocus? = null

    /** The camera may restart shortly after a tap, for example for HDR. The tap still counts for the same lens. */
    private fun resumeFocus(current: ActiveSession) {
        val held = interruptedFocus ?: return
        interruptedFocus = null
        val left = held.until - SystemClock.elapsedRealtime()
        if (held.lens != current.lens.id || held.point !== controls.focus || left <= 0) return
        holdFocus(current, held.point, left)
    }

    /** Focuses on a tapped [point] until the scene changes or [forMs] pass. */
    private fun holdFocus(current: ActiveSession, point: FocusPoint?, forMs: Long = FOCUS_HOLD_MS) {
        current.focusTimeout?.cancel()
        current.heldFocus = point
        current.heldUntil = SystemClock.elapsedRealtime() + forMs
        startPreview(current)
        if (point == null) return
        if (current.lens.canMeterFocus && !current.isFocusManual) {
            trigger(current, CaptureRequest.CONTROL_AF_TRIGGER, CaptureRequest.CONTROL_AF_TRIGGER_START)
        }
        current.focusTimeout = scope.launch {
            withTimeoutOrNull(forMs) {
                delay(SCENE_SETTLE_MS)
                current.latest.first {
                    it?.get(CaptureResult.CONTROL_AF_SCENE_CHANGE) == CaptureResult.CONTROL_AF_SCENE_CHANGE_DETECTED
                }
            }
            // A photo being taken keeps the focus it was promised.
            oneStill.withLock {
                // While focus is locked, the point stays until the lock is taken off.
                if (active !== current || current.heldFocus !== point || current.isFocusLocked) return@withLock
                current.heldFocus = null
                try {
                    startPreview(current)
                } catch (_: CameraAccessException) {
                    // The device callback reports the loss.
                } catch (_: IllegalStateException) {
                    // The session is being replaced.
                }
            }
        }
    }

    override suspend fun startRecording(target: RecordingTarget) = withContext(dispatcher) {
        val current = active
        val recorder = current?.recorder
        if (recorder == null || _state.value != EngineState.Previewing) throw EngineException(reason = null)
        val rotation = outputRotation(current.lens.sensorOrientation, target.deviceRotation, current.lens.facing)
        try {
            recorder.start(target, rotation) { cause -> if (active === current) endRecording(current, cause) }
            beforeStep(Step.SHOW_RECORDING)
            startPreview(current)
            _state.value = EngineState.Recording(paused = false)
        } catch (_: IOException) {
            throw EngineException(FailureReason.DEVICE_ERROR)
        } catch (e: CameraAccessException) {
            recorder.stop(StopCause.INTERRUPTED)
            throw EngineException(reasonFor(e))
        } catch (_: IllegalStateException) {
            // The session was replaced while the recorder was starting.
            if (recorder.isRecording) recorder.stop(StopCause.INTERRUPTED)
            throw EngineException(FailureReason.DEVICE_ERROR)
        }
    }

    override suspend fun pauseRecording() = withContext(dispatcher) {
        currentRecorder().pause()
        _state.value = EngineState.Recording(paused = true)
    }

    override suspend fun resumeRecording() = withContext(dispatcher) {
        currentRecorder().resume()
        _state.value = EngineState.Recording(paused = false)
    }

    override suspend fun stopRecording(): RecordingResult = withContext(dispatcher) {
        currentRecorder()
        finishRecording(active!!, StopCause.USER)
    }

    private fun currentRecorder(): VideoRecorder =
        active?.recorder?.takeIf { it.isRecording } ?: throw EngineException(reason = null)

    private fun endRecording(current: ActiveSession, cause: StopCause) {
        if (current.recorder?.isRecording != true) return
        recordingEnded.tryEmit(finishRecording(current, cause))
    }

    private fun finishRecording(current: ActiveSession, cause: StopCause): RecordingResult {
        val recorder = current.recorder!!
        recorder.takesFrames = false
        try {
            // Frames sent to a stopped recorder could block the camera.
            startPreview(current)
        } catch (_: CameraAccessException) {
            // The device callback reports the loss.
        } catch (_: IllegalStateException) {
            // The session is being replaced.
        }
        val result = recorder.stop(cause)
        if (_state.value is EngineState.Recording) _state.value = EngineState.Previewing
        return result
    }

    override suspend fun close(owner: Any?) {
        withContext(NonCancellable + dispatcher) {
            if (owner != null && owner !== this@Camera2Engine.owner) return@withContext
            wanted = null
            openJob?.cancelAndJoin()
            mutex.withLock {
                finishStill()
                // Somebody else may have opened the camera while the photo was finishing.
                if (wanted != null) return@withLock
                closeDevice()
                _previewSize.value = null
                _state.value = EngineState.Closed
            }
        }
    }

    /** Call [close] first. The engine cannot be used afterwards. */
    fun release() {
        manager.unregisterAvailabilityCallback(availability)
        scope.cancel()
        thread.quitSafely()
    }

    private suspend fun openLocked(config: SessionConfig) {
        _state.value = EngineState.Opening
        try {
            val lens = _lenses.value.find { it.id == config.lens }
                ?: throw EngineException(FailureReason.DISCONNECTED)
            finishStill()
            closeSession()
            if (open?.device?.id != lens.id.cameraId) {
                closeDevice()
                openDevice(lens.id.cameraId)
            }
            if (StreamPlanner.plans(lens, config).none { startSession(lens, config, it) }) {
                throw EngineException(FailureReason.SESSION_REFUSED)
            }
            _state.value = EngineState.Previewing
        } catch (e: EngineException) {
            fail(e.reason ?: FailureReason.DEVICE_ERROR)
        } catch (e: CameraAccessException) {
            fail(reasonFor(e))
        } catch (e: IllegalArgumentException) {
            // Android does not know the camera, because its camera process has just died. It tells when it is back.
            Log.w(TAG, "The camera is gone", e)
            fail(FailureReason.DISCONNECTED)
        }
    }

    private suspend fun fail(reason: FailureReason) {
        recordError(reason)
        closeDevice()
        _state.value = EngineState.Failed(reason)
    }

    // The permission is checked here; lint cannot follow it into the callback builder.
    @SuppressLint("MissingPermission")
    private suspend fun openDevice(id: String) {
        if (context.checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            throw EngineException(FailureReason.NO_PERMISSION)
        }
        beforeStep(Step.OPEN_DEVICE)
        val closed = CompletableDeferred<Unit>()
        val device = suspendCancellableCoroutine { waiting ->
            manager.openCamera(
                id,
                object : CameraDevice.StateCallback() {
                    override fun onOpened(camera: CameraDevice) {
                        deviceOpenCount++
                        waiting.resume(camera) { _, unused, _ -> unused.close() }
                    }

                    override fun onDisconnected(camera: CameraDevice) = lost(camera, FailureReason.DISCONNECTED)

                    override fun onError(camera: CameraDevice, error: Int) = lost(camera, reasonFor(error))

                    override fun onClosed(camera: CameraDevice) {
                        closed.complete(Unit)
                    }

                    private fun lost(camera: CameraDevice, reason: FailureReason) {
                        if (waiting.isActive) {
                            camera.close()
                            waiting.resumeWithException(EngineException(reason))
                        } else {
                            onDeviceLost(camera, reason)
                        }
                    }
                },
                handler,
            )
        }
        open = OpenDevice(device, closed)
        openCameraId = id
    }

    private fun onDeviceLost(camera: CameraDevice, reason: FailureReason) {
        camera.close()
        if (open?.device !== camera) return
        val retry = reason == FailureReason.DEVICE_ERROR && !reopenedAfterError
        openJob?.cancel()
        openJob = scope.launch {
            mutex.withLock {
                fail(reason)
                val config = wanted
                if (retry && config != null) {
                    reopenedAfterError = true
                    openLocked(config)
                }
            }
        }
    }

    /** Returns false if the camera refuses this combination of outputs. */
    private suspend fun startSession(lens: LensCapabilities, config: SessionConfig, plan: StreamPlan): Boolean {
        _previewSize.value = plan.preview
        val preview = previewTarget.first { it != null && it.size == plan.preview }!!.surface

        val still = StillCapture.of(plan, handler)
        val analysis = plan.analysis?.let { analysisReader(it) }
        val recorder = plan.video?.let { VideoRecorder(context, config.video!!) }
        var session: CameraCaptureSession? = null
        try {
            beforeStep(Step.CONFIGURE_OUTPUTS)
            recorder?.prepareSurface()
            val outputs = listOfNotNull(preview, analysis?.surface, recorder?.surface) + still?.surfaces.orEmpty()
            session = createSession(outputs) ?: return false
            val started = ActiveSession(
                session, lens, config, preview, plan.preview, still, analysis, recorder,
            )
            startPreview(started)
            active = started
            _liveFrames.value = analysis != null
            _uncompressed.value = plan.stillIsYuv
            resumeFocus(started)
            if (started.isFocusLocked) lockFocus(started)
            return true
        } catch (e: IllegalArgumentException) {
            // Thrown for unsupported sizes and for a surface that has just been destroyed.
            Log.w(TAG, "Outputs refused: $plan", e)
            return false
        } catch (e: IOException) {
            Log.w(TAG, "Encoder refused: ${config.video}", e)
            return false
        } finally {
            if (active == null) {
                session?.close()
                still?.close()
                analysis?.close()
                recorder?.release()
            }
        }
    }

    private fun analysisReader(size: PixelSize) =
        ImageReader.newInstance(size.width, size.height, ImageFormat.YUV_420_888, ANALYSIS_BUFFERS).apply {
            setOnImageAvailableListener({ reader ->
                reader.acquireLatestImage()?.use { image -> analyzer?.invoke(image) }
            }, handler)
        }

    private suspend fun createSession(surfaces: List<Surface>): CameraCaptureSession? {
        val device = open?.device ?: throw EngineException(FailureReason.DISCONNECTED)
        return suspendCancellableCoroutine { waiting ->
            val callback = object : CameraCaptureSession.StateCallback() {
                override fun onConfigured(session: CameraCaptureSession) =
                    waiting.resume(session) { _, unused, _ -> unused.close() }

                override fun onConfigureFailed(session: CameraCaptureSession) {
                    Log.w(TAG, "The camera refused ${surfaces.size} outputs")
                    waiting.resume(null) { _, _, _ -> }
                }
            }
            try {
                device.createCaptureSession(
                    SessionConfiguration(
                        SessionConfiguration.SESSION_REGULAR,
                        surfaces.map { OutputConfiguration(it) },
                        { handler.post(it) },
                        callback,
                    ),
                )
            } catch (_: IllegalStateException) {
                waiting.resumeWithException(EngineException(FailureReason.DISCONNECTED))
            }
        }
    }

    private fun startPreview(session: ActiveSession) {
        if (session.series != null) return
        val request = previewRequest(session) ?: return
        val callback = object : CameraCaptureSession.CaptureCallback() {
            override fun onCaptureCompleted(
                source: CameraCaptureSession,
                request: CaptureRequest,
                result: TotalCaptureResult,
            ) {
                session.latest.value = result
                // Results still arrive after closing, and would count for the next lens.
                if (session === active) publish(result)
            }
        }
        session.session.setRepeatingRequest(request.build(), callback, handler)
    }

    private fun publish(result: TotalCaptureResult) {
        val now = SystemClock.elapsedRealtime()
        if (now < nextReadingAt) return
        nextReadingAt = now + READING_INTERVAL_MS
        _readings.value = readingsOf(result)
    }

    private fun readingsOf(result: TotalCaptureResult) = CameraReadings(
        effectiveIso(result[CaptureResult.SENSOR_SENSITIVITY], result[CaptureResult.CONTROL_POST_RAW_SENSITIVITY_BOOST]),
        result[CaptureResult.SENSOR_EXPOSURE_TIME],
        result[CaptureResult.LENS_FOCUS_DISTANCE],
        lampsOf(result[CaptureResult.STATISTICS_SCENE_FLICKER]),
    )

    private fun previewRequest(session: ActiveSession): CaptureRequest.Builder? {
        val device = open?.device ?: return null
        val manual = manualFor(session, controls.manual)
        val shown = manual.copy(exposure = manual.exposure?.let { previewExposure(it, session.lens) })
        val template =
            if (session.mode == CaptureMode.VIDEO) CameraDevice.TEMPLATE_RECORD else CameraDevice.TEMPLATE_PREVIEW
        return device.createCaptureRequest(template).apply {
            session.previewSurfaces.forEach { addTarget(it) }
            session.recorder?.takeIf { it.takesFrames }?.let { addTarget(it.surface) }
            applyControls(session, shown)
        }
    }

    private fun continuousFocus(mode: CaptureMode) = if (mode == CaptureMode.VIDEO) {
        CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO
    } else {
        CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE
    }

    private fun canFocus(lens: LensCapabilities, mode: CaptureMode): Boolean {
        val modes = manager.getCameraCharacteristics(lens.id.cameraId)[CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES]
        return modes != null && continuousFocus(mode) in modes
    }

    private fun CaptureRequest.Builder.applyControls(current: ActiveSession, manual: ManualControls) {
        val lens = current.lens
        val info = manager.getCameraCharacteristics(lens.id.cameraId)
        if (canFocus(lens, current.mode)) set(CaptureRequest.CONTROL_AF_MODE, continuousFocus(current.mode))

        if (current.mode == CaptureMode.VIDEO) applyVideo(current, info)

        // A video can only be lit all the time.
        val usable = lens.hasFlash && (current.mode != CaptureMode.VIDEO || controls.flash == FlashMode.TORCH)
        val flash = if (usable) controls.flash else FlashMode.OFF
        set(
            CaptureRequest.CONTROL_AE_MODE,
            when (flash) {
                FlashMode.AUTO -> CaptureRequest.CONTROL_AE_MODE_ON_AUTO_FLASH
                FlashMode.ON -> CaptureRequest.CONTROL_AE_MODE_ON_ALWAYS_FLASH
                FlashMode.OFF, FlashMode.TORCH -> CaptureRequest.CONTROL_AE_MODE_ON
            },
        )
        if (flash == FlashMode.TORCH) set(CaptureRequest.FLASH_MODE, CaptureRequest.FLASH_MODE_TORCH)
        set(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION, controls.evIndex.coerceIn(lens.evMin, lens.evMax))
        applyManual(manual, info, flash)

        val sensor = info[CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE] ?: return
        var visible = Area(0, 0, sensor.width(), sensor.height())
        val zoom = controls.zoom.coerceIn(lens.zoomMin, lens.zoomMax)
        if (lens.usesZoomRatio && Build.VERSION.SDK_INT >= 30) {
            set(CaptureRequest.CONTROL_ZOOM_RATIO, zoom)
        } else {
            val width = (visible.width / zoom).toInt()
            val height = (visible.height / zoom).toInt()
            val left = (visible.width - width) / 2
            val top = (visible.height - height) / 2
            visible = Area(left, top, left + width, top + height)
            set(CaptureRequest.SCALER_CROP_REGION, visible.toRect())
        }

        current.heldFocus?.let { point ->
            val onSensor = focusToSensor(point, lens.sensorOrientation, mirrored = lens.facing == Facing.FRONT)
            val aspect = current.previewSize.width.toFloat() / current.previewSize.height
            val area = MeteringRectangle(
                meteringArea(onSensor, visible, aspect).toRect(),
                MeteringRectangle.METERING_WEIGHT_MAX,
            )
            if (lens.canMeterFocus && manual.focusDioptres == null) {
                set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_AUTO)
                set(CaptureRequest.CONTROL_AF_REGIONS, arrayOf(area))
            }
            if (lens.canMeterExposure) set(CaptureRequest.CONTROL_AE_REGIONS, arrayOf(area))
        }
    }

    /** Comes after the automatic settings, which it replaces where the user has taken over. */
    private fun CaptureRequest.Builder.applyManual(
        manual: ManualControls,
        info: CameraCharacteristics,
        flash: FlashMode,
    ) {
        manual.exposure?.let {
            set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_OFF)
            set(CaptureRequest.SENSOR_SENSITIVITY, it.iso)
            set(CaptureRequest.SENSOR_EXPOSURE_TIME, it.shutterNs)
            if (info[CameraCharacteristics.CONTROL_POST_RAW_SENSITIVITY_BOOST_RANGE]?.contains(NO_BOOST) == true) {
                set(CaptureRequest.CONTROL_POST_RAW_SENSITIVITY_BOOST, NO_BOOST)
            }
            val isPhoto = get(CaptureRequest.CONTROL_CAPTURE_INTENT) == CaptureRequest.CONTROL_CAPTURE_INTENT_STILL_CAPTURE
            // Without automatic exposure, the flash has to be asked for directly.
            if (flash == FlashMode.ON && isPhoto) set(CaptureRequest.FLASH_MODE, CaptureRequest.FLASH_MODE_SINGLE)
        }
        manual.focusDioptres?.let {
            set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_OFF)
            set(CaptureRequest.LENS_FOCUS_DISTANCE, it)
        }
        if (manual.lock && info[CameraCharacteristics.CONTROL_AE_LOCK_AVAILABLE] == true) {
            set(CaptureRequest.CONTROL_AE_LOCK, true)
        }
        if (manual.holdsWhiteBalance && info[CameraCharacteristics.CONTROL_AWB_LOCK_AVAILABLE] == true) {
            set(CaptureRequest.CONTROL_AWB_LOCK, true)
        }
        when (val balance = manual.whiteBalance) {
            WhiteBalance.Auto, WhiteBalance.Locked -> Unit
            is WhiteBalance.Preset -> set(CaptureRequest.CONTROL_AWB_MODE, balance.awbMode)
            is WhiteBalance.Temperature -> {
                val calibration = info.colorCalibration() ?: return
                val (red, green, blue) = WhiteBalanceMath.gains(balance.kelvin, calibration)
                val matrix = WhiteBalanceMath.toSrgb(balance.kelvin, calibration)
                set(CaptureRequest.CONTROL_AWB_MODE, CaptureRequest.CONTROL_AWB_MODE_OFF)
                set(CaptureRequest.COLOR_CORRECTION_MODE, CaptureRequest.COLOR_CORRECTION_MODE_TRANSFORM_MATRIX)
                set(CaptureRequest.COLOR_CORRECTION_GAINS, RggbChannelVector(red, green, green, blue))
                val rationals = Array(9) { Rational((matrix[it] * MATRIX_SCALE).roundToInt(), MATRIX_SCALE) }
                set(CaptureRequest.COLOR_CORRECTION_TRANSFORM, ColorSpaceTransform(rationals))
            }
        }
    }

    /** Whether focus has to stay where automatic focus left it. */
    private val ActiveSession.isFocusLocked
        get() = manualFor(this, controls.manual).let { it.lock && it.focusDioptres == null }

    private val ActiveSession.isFocusManual get() = manualFor(this, controls.manual).focusDioptres != null

    private fun CaptureRequest.Builder.applyVideo(current: ActiveSession, info: CameraCharacteristics) {
        val fps = current.config.video?.fps ?: return
        // The steadiest range that reaches the wanted rate keeps the clip smooth in low light.
        info[CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES]?.filter { it.upper == fps }
            ?.maxByOrNull { it.lower }
            ?.let { set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, it) }
        if (current.lens.videoStabilization) {
            val mode = if (current.config.stabilize) {
                CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_ON
            } else {
                CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_OFF
            }
            set(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE, mode)
        }
    }

    private fun Area.toRect() = Rect(left, top, right, bottom)

    private fun closeSession() {
        val current = active ?: return
        endRecording(current, StopCause.INTERRUPTED)
        // A lost camera may never say that its exposures have ended.
        current.series?.interrupt()
        current.heldFocus?.let { interruptedFocus = HeldFocus(it, current.lens.id, current.heldUntil) }
        active = null
        _liveFrames.value = false
        _uncompressed.value = false
        _readings.value = null
        nextReadingAt = 0
        current.focusTimeout?.cancel()
        current.session.close()
        current.still?.close()
        current.analysis?.close()
        current.recorder?.release()
    }

    /** Waits for the camera to be free, since opening the next one too early can fail. */
    private suspend fun closeDevice() = withContext(NonCancellable) {
        closeSession()
        val current = open ?: return@withContext
        open = null
        openCameraId = null
        current.device.close()
        withTimeoutOrNull(CLOSE_TIMEOUT_MS) { current.closed.await() }
        Unit
    }

    private fun recordError(reason: FailureReason) = synchronized(errors) {
        if (errors.size == MAX_ERRORS) errors.removeFirst()
        errors.addLast(reason.name)
    }

    private fun reasonFor(e: CameraAccessException) = when (e.reason) {
        CameraAccessException.CAMERA_IN_USE, CameraAccessException.MAX_CAMERAS_IN_USE -> FailureReason.IN_USE
        CameraAccessException.CAMERA_DISCONNECTED -> FailureReason.DISCONNECTED
        CameraAccessException.CAMERA_DISABLED -> FailureReason.DISABLED
        else -> FailureReason.DEVICE_ERROR
    }

    private fun reasonFor(deviceError: Int) = when (deviceError) {
        CameraDevice.StateCallback.ERROR_CAMERA_IN_USE,
        CameraDevice.StateCallback.ERROR_MAX_CAMERAS_IN_USE,
        -> FailureReason.IN_USE

        CameraDevice.StateCallback.ERROR_CAMERA_DISABLED -> FailureReason.DISABLED
        else -> FailureReason.DEVICE_ERROR
    }

    private companion object {
        const val TAG = "Camera2Engine"
        val RETRY_WHEN_FREE = setOf(FailureReason.IN_USE, FailureReason.DISCONNECTED)
        const val JPEG_QUALITY: Byte = 97
        const val FRAME_TIMEOUT_MS = 500L
        const val READING_INTERVAL_MS = 200L
        const val NO_BOOST = 100

        /** From least to more. */
        val PLAIN_SMOOTHING = listOf(
            CaptureRequest.NOISE_REDUCTION_MODE_OFF,
            CaptureRequest.NOISE_REDUCTION_MODE_MINIMAL,
            CaptureRequest.NOISE_REDUCTION_MODE_FAST,
        )
        const val MATRIX_SCALE = 10_000
        const val FOCUS_HOLD_MS = 5_000L
        const val EXPOSURE_TIMEOUT_MS = 1_000L

        // Focusing itself changes the picture, which must not count as a new scene.
        const val SCENE_SETTLE_MS = 1_000L
        const val ANALYSIS_BUFFERS = 2
        const val CLOSE_TIMEOUT_MS = 2_000L
        const val STILL_GRACE_MS = 10_000L
        const val MAX_ERRORS = 20
    }
}
