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
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.SessionConfiguration
import android.media.Image
import android.media.ImageReader
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.view.Surface
import io.github.loupgarou911xd.camera.core.camera.CameraEngine
import io.github.loupgarou911xd.camera.core.camera.CaptureControls
import io.github.loupgarou911xd.camera.core.camera.CaptureMode
import io.github.loupgarou911xd.camera.core.camera.CapturedFrame
import io.github.loupgarou911xd.camera.core.camera.DeviceInfo
import io.github.loupgarou911xd.camera.core.camera.EngineException
import io.github.loupgarou911xd.camera.core.camera.EngineState
import io.github.loupgarou911xd.camera.core.camera.FailureReason
import io.github.loupgarou911xd.camera.core.camera.FlashMode
import io.github.loupgarou911xd.camera.core.camera.LensCapabilities
import io.github.loupgarou911xd.camera.core.camera.PreviewTarget
import io.github.loupgarou911xd.camera.core.camera.QuirkRegistry
import io.github.loupgarou911xd.camera.core.camera.RecordingResult
import io.github.loupgarou911xd.camera.core.camera.RecordingTarget
import io.github.loupgarou911xd.camera.core.camera.SessionConfig
import io.github.loupgarou911xd.camera.core.camera.StillRequest
import io.github.loupgarou911xd.camera.core.camera.StreamPlan
import io.github.loupgarou911xd.camera.core.camera.StreamPlanner
import io.github.loupgarou911xd.camera.core.settings.PixelSize
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.android.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resumeWithException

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

    override val state = _state.asStateFlow()
    override val lenses = _lenses.asStateFlow()
    override val previewSize: StateFlow<PixelSize?> = _previewSize.asStateFlow()
    override val recordingEnded = MutableSharedFlow<RecordingResult>()
    override val recentErrors: List<String> get() = synchronized(errors) { errors.toList() }

    private class OpenDevice(val device: CameraDevice, val closed: CompletableDeferred<Unit>)

    private class ActiveSession(
        val session: CameraCaptureSession,
        val lens: LensCapabilities,
        val mode: CaptureMode,
        val previewSurfaces: List<Surface>,
        val readers: List<ImageReader>,
    )

    private var wanted: SessionConfig? = null
    private var openJob: Job? = null
    private var reopenedAfterError = false
    private var open: OpenDevice? = null
    private var active: ActiveSession? = null
    private var controls = CaptureControls()

    @Volatile
    private var analyzer: ((Image) -> Unit)? = null

    @Volatile
    internal var deviceOpenCount = 0
        private set

    @Volatile
    internal var openCameraId: String? = null
        private set

    private val availability = object : CameraManager.AvailabilityCallback() {
        override fun onCameraAvailable(cameraId: String) {
            val failed = _state.value as? EngineState.Failed ?: return
            val config = wanted ?: return
            if (config.lens.cameraId == cameraId && failed.reason in RETRY_WHEN_FREE) startOpening(config)
        }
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

    override suspend fun open(config: SessionConfig) {
        withContext(dispatcher) {
            reopenedAfterError = false
            startOpening(config)
        }.join()
    }

    /** The newest request wins; an older one that is still waiting is dropped. */
    private fun startOpening(config: SessionConfig): Job {
        wanted = config
        openJob?.cancel()
        return scope.launch { mutex.withLock { openLocked(config) } }.also { openJob = it }
    }

    override fun attachPreview(target: PreviewTarget?) {
        previewTarget.value = target
        scope.launch {
            if (openJob?.isActive == true) return@launch
            if (target == null) {
                mutex.withLock { if (previewTarget.value == null) closeSession() }
            } else if (active == null && _state.value == EngineState.Previewing) {
                wanted?.let { startOpening(it) }
            }
        }
    }

    override fun setAnalyzer(analyzer: ((Image) -> Unit)?) {
        this.analyzer = analyzer
    }

    override fun update(controls: CaptureControls) {
        scope.launch {
            this@Camera2Engine.controls = controls
            active?.let { current ->
                try {
                    startPreview(current)
                } catch (_: CameraAccessException) {
                    // The device callback reports the loss.
                } catch (_: IllegalStateException) {
                    // The session is being replaced and will pick up the new controls.
                }
            }
        }
    }

    override suspend fun capture(request: StillRequest): CapturedFrame = throw EngineException(reason = null)

    override suspend fun startRecording(target: RecordingTarget): Unit = throw EngineException(reason = null)

    override suspend fun pauseRecording(): Unit = throw EngineException(reason = null)

    override suspend fun resumeRecording(): Unit = throw EngineException(reason = null)

    override suspend fun stopRecording(): RecordingResult = throw EngineException(reason = null)

    override suspend fun close() {
        withContext(NonCancellable + dispatcher) {
            wanted = null
            openJob?.cancelAndJoin()
            mutex.withLock {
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
            closeSession()
            if (open?.device?.id != lens.id.cameraId) {
                closeDevice()
                openDevice(lens.id.cameraId)
            }
            if (!startSession(lens, config, reduced = false) && !startSession(lens, config, reduced = true)) {
                throw EngineException(FailureReason.SESSION_REFUSED)
            }
            _state.value = EngineState.Previewing
        } catch (e: EngineException) {
            fail(e.reason ?: FailureReason.DEVICE_ERROR)
        } catch (e: CameraAccessException) {
            fail(reasonFor(e))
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
    private suspend fun startSession(lens: LensCapabilities, config: SessionConfig, reduced: Boolean): Boolean {
        val plan = StreamPlanner.plan(lens, config.mode, config.format, config.video, reduced)
        _previewSize.value = plan.preview
        val preview = previewTarget.first { it != null && it.size == plan.preview }!!.surface

        val still = plan.still?.let { stillReader(it, plan) }
        val analysis = plan.analysis?.let { analysisReader(it) }
        val readers = listOfNotNull(still, analysis)
        var session: CameraCaptureSession? = null
        try {
            session = createSession(listOf(preview) + readers.map { it.surface }) ?: return false
            val started = ActiveSession(
                session, lens, config.mode, listOfNotNull(preview, analysis?.surface), readers,
            )
            startPreview(started)
            active = started
            return true
        } catch (_: IllegalArgumentException) {
            // Thrown for unsupported sizes and for a surface that has just been destroyed.
            return false
        } finally {
            if (active == null) {
                session?.close()
                readers.forEach { it.close() }
            }
        }
    }

    private fun stillReader(size: PixelSize, plan: StreamPlan) = ImageReader.newInstance(
        size.width,
        size.height,
        if (plan.stillIsYuv) ImageFormat.YUV_420_888 else ImageFormat.JPEG,
        STILL_BUFFERS,
    )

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
                    waiting.resume(session) { _, unused, _ -> unused?.close() }

                override fun onConfigureFailed(session: CameraCaptureSession) =
                    waiting.resume(null) { _, _, _ -> }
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
        val device = open?.device ?: return
        val template =
            if (session.mode == CaptureMode.VIDEO) CameraDevice.TEMPLATE_RECORD else CameraDevice.TEMPLATE_PREVIEW
        val request = device.createCaptureRequest(template).apply {
            session.previewSurfaces.forEach { addTarget(it) }
            applyControls(session.lens, session.mode)
        }
        session.session.setRepeatingRequest(request.build(), null, handler)
    }

    private fun CaptureRequest.Builder.applyControls(lens: LensCapabilities, mode: CaptureMode) {
        val info = manager.getCameraCharacteristics(lens.id.cameraId)
        val continuousFocus = if (mode == CaptureMode.VIDEO) {
            CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO
        } else {
            CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE
        }
        val focusModes = info[CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES] ?: IntArray(0)
        if (continuousFocus in focusModes) set(CaptureRequest.CONTROL_AF_MODE, continuousFocus)

        if (lens.hasFlash && controls.flash == FlashMode.TORCH) {
            set(CaptureRequest.FLASH_MODE, CaptureRequest.FLASH_MODE_TORCH)
        }
        set(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION, controls.evIndex.coerceIn(lens.evMin, lens.evMax))

        val zoom = controls.zoom.coerceIn(lens.zoomMin, lens.zoomMax)
        if (lens.usesZoomRatio && Build.VERSION.SDK_INT >= 30) {
            set(CaptureRequest.CONTROL_ZOOM_RATIO, zoom)
        } else {
            info[CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE]?.let { area ->
                val width = (area.width() / zoom).toInt()
                val height = (area.height() / zoom).toInt()
                val left = (area.width() - width) / 2
                val top = (area.height() - height) / 2
                set(CaptureRequest.SCALER_CROP_REGION, Rect(left, top, left + width, top + height))
            }
        }
    }

    private fun closeSession() {
        val current = active ?: return
        active = null
        current.session.close()
        current.readers.forEach { it.close() }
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
        val RETRY_WHEN_FREE = setOf(FailureReason.IN_USE, FailureReason.DISCONNECTED)
        const val STILL_BUFFERS = 3
        const val ANALYSIS_BUFFERS = 2
        const val CLOSE_TIMEOUT_MS = 2_000L
        const val MAX_ERRORS = 20
    }
}
