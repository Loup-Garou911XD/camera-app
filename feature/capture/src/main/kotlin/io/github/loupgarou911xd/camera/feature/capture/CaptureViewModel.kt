// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.feature.capture

import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.location.Location
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import io.github.loupgarou911xd.camera.core.camera.CameraEngine
import io.github.loupgarou911xd.camera.core.camera.CaptureControls
import io.github.loupgarou911xd.camera.core.camera.CaptureMode
import io.github.loupgarou911xd.camera.core.camera.CapturedFrame
import io.github.loupgarou911xd.camera.core.camera.EngineException
import io.github.loupgarou911xd.camera.core.camera.EngineState
import io.github.loupgarou911xd.camera.core.camera.Facing
import io.github.loupgarou911xd.camera.core.camera.FlashMode
import io.github.loupgarou911xd.camera.core.camera.FocusPoint
import io.github.loupgarou911xd.camera.core.camera.ImageData
import io.github.loupgarou911xd.camera.core.camera.LensCapabilities
import io.github.loupgarou911xd.camera.core.camera.LensCatalog
import io.github.loupgarou911xd.camera.core.camera.LensChoice
import io.github.loupgarou911xd.camera.core.camera.PreviewTarget
import io.github.loupgarou911xd.camera.core.camera.RecordingResult
import io.github.loupgarou911xd.camera.core.camera.RecordingTarget
import io.github.loupgarou911xd.camera.core.camera.SessionConfig
import io.github.loupgarou911xd.camera.core.camera.StillRequest
import io.github.loupgarou911xd.camera.core.camera.StopCause
import io.github.loupgarou911xd.camera.core.camera.StreamPlanner
import io.github.loupgarou911xd.camera.core.camera.VideoProfiles
import io.github.loupgarou911xd.camera.core.media.PendingMedia
import io.github.loupgarou911xd.camera.core.media.PhotoJob
import io.github.loupgarou911xd.camera.core.media.PhotoMetadata
import io.github.loupgarou911xd.camera.core.media.PhotoSaver
import io.github.loupgarou911xd.camera.core.media.PhotoSource
import io.github.loupgarou911xd.camera.core.media.SaveResult
import io.github.loupgarou911xd.camera.core.media.VideoSaver
import io.github.loupgarou911xd.camera.core.media.YuvPlane
import io.github.loupgarou911xd.camera.core.settings.AppSettings
import io.github.loupgarou911xd.camera.core.settings.PixelSize
import io.github.loupgarou911xd.camera.core.settings.PrivacyLevel
import io.github.loupgarou911xd.camera.core.settings.SettingsRepository
import io.github.loupgarou911xd.camera.core.settings.VideoProfile
import java.io.IOException
import java.time.Instant
import javax.inject.Inject
import kotlin.time.Duration
import kotlin.time.TimeSource
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

sealed interface CaptureMessage {
    /** The user may still save the photo with its details by choosing [CaptureActions.onSaveAsIs]. */
    data object CannotRemoveDetails : CaptureMessage
    data object StorageFull : CaptureMessage
    data object SaveFailed : CaptureMessage
    data object CaptureFailed : CaptureMessage
    data object UsedDefaultFolder : CaptureMessage
    data object RecordingWithoutSound : CaptureMessage
    data object RecordingInterrupted : CaptureMessage
    data object RecordingRanOutOfSpace : CaptureMessage
    data object RecordingFailed : CaptureMessage
    data object NothingRecorded : CaptureMessage
}

data class CaptureUiState(
    val engine: EngineState = EngineState.Closed,
    val previewSize: PixelSize? = null,
    val mode: CaptureMode = CaptureMode.PHOTO,
    val canScan: Boolean = false,
    val canRecord: Boolean = false,
    /** False while another app waits for one kind of shot. */
    val canChangeMode: Boolean = true,
    val lens: LensCapabilities? = null,
    val choices: List<LensChoice> = emptyList(),
    val canFlip: Boolean = false,
    val controls: CaptureControls = CaptureControls(),
    val countdown: Int? = null,
    /** Without pauses; null while not recording. */
    val recordedSeconds: Int? = null,
    val shutterEnabled: Boolean = false,
    val settings: AppSettings = AppSettings(),
    /** What was taken since this screen opened, oldest first. */
    val shots: List<String> = emptyList(),
    val message: CaptureMessage? = null,
) {
    val lastShot get() = shots.lastOrNull()
    val isRecording get() = engine is EngineState.Recording
}

/** Everything the controls on the capture screen can ask for. */
interface CaptureActions {
    /** Takes a photo, or starts or stops a clip. */
    fun onShutter()

    /** Pauses the clip, or continues it. */
    fun onPause()
    fun onMode(mode: CaptureMode)
    fun onZoom(zoom: Float)
    fun onLens(choice: LensChoice)
    fun onFlipCamera()
    fun onFocus(point: FocusPoint)
    fun onExposure(evIndex: Int)
    fun onFlash(mode: FlashMode)
    fun onTimer(seconds: Int)
    fun onPrivacy(level: PrivacyLevel)
    fun onRetry()
    fun onSaveAsIs()
    fun onMessageShown()
    fun onDoNotSave()
}

@HiltViewModel
class CaptureViewModel @Inject constructor(
    private val engine: CameraEngine,
    private val saver: PhotoSaver,
    private val videoSaver: VideoSaver,
    private val settings: SettingsRepository,
    private val location: LocationSource,
    private val microphone: Microphone,
) : ViewModel(), CaptureActions {
    private data class Local(
        /** False while the camera opens, switches or closes. The engine shows this a little later. */
        val isOpen: Boolean = false,
        val mode: CaptureMode = CaptureMode.PHOTO,
        val canChangeMode: Boolean = true,
        val facing: Facing = Facing.BACK,
        val choice: LensChoice? = null,
        val choices: List<LensChoice> = emptyList(),
        val canFlip: Boolean = false,
        val controls: CaptureControls = CaptureControls(),
        val countdown: Int? = null,
        val recordedSeconds: Int? = null,
        val shots: List<String> = emptyList(),
        val message: CaptureMessage? = null,
        /** Files that could not be cleaned. The user decides about each, oldest first. */
        val uncleaned: List<SaveResult.StripFailed> = emptyList(),
    )

    private class Clip(val media: PendingMedia, val privacy: PrivacyLevel)

    internal var timeSource: TimeSource = TimeSource.Monotonic

    private val local = MutableStateFlow(Local())
    private var started = false
    private var opening: Job? = null
    private var closing: Job? = null
    private var shot: Job? = null
    private var shown: PreviewTarget? = null
    private var deviceRotation = 0

    /** What the open camera records, or null in photo mode. */
    private var video: VideoProfile? = null
    private var isScanning = false
    private var clip: Clip? = null
    private var isStartingClip = false
    private var clock: Job? = null
    private var place: Location? = null
    private var locating: Job? = null

    val state: StateFlow<CaptureUiState> =
        combine(engine.state, engine.previewSize, saver.busy, settings.settings, local) { engine, size, busy, settings, local ->
            val canRecord = local.choice?.lens?.videoProfiles.orEmpty().isNotEmpty()
            val canScan = local.choice?.lens?.let(StreamPlanner::analysisSize) != null
            val mode = when (local.mode) {
                CaptureMode.SCAN -> if (canScan) CaptureMode.SCAN else CaptureMode.PHOTO
                CaptureMode.VIDEO -> if (canRecord) CaptureMode.VIDEO else CaptureMode.PHOTO
                CaptureMode.PHOTO, CaptureMode.PRO -> CaptureMode.PHOTO
            }
            val isReady = local.isOpen && engine == EngineState.Previewing && when (mode) {
                CaptureMode.SCAN -> false
                CaptureMode.PHOTO, CaptureMode.PRO -> !busy
                CaptureMode.VIDEO -> true
            }
            CaptureUiState(
                engine = engine,
                previewSize = size,
                mode = mode,
                canScan = canScan,
                canRecord = canRecord,
                canChangeMode = local.canChangeMode,
                lens = local.choice?.lens,
                choices = local.choices,
                canFlip = local.canFlip,
                controls = local.controls,
                countdown = local.countdown,
                recordedSeconds = local.recordedSeconds,
                shutterEnabled = isReady || engine is EngineState.Recording,
                settings = settings,
                shots = local.shots,
                message = if (local.uncleaned.isEmpty()) local.message else CaptureMessage.CannotRemoveDetails,
            )
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), CaptureUiState())

    init {
        viewModelScope.launch {
            // The camera must deliver different data for each of these.
            settings.settings.map { Triple(it.format, it.video, it.stabilize) }.distinctUntilChanged().drop(1)
                .collect { if (started && !isClipOpen) reopen() }
        }
        viewModelScope.launch {
            settings.settings.map { it.wantsLocation }.distinctUntilChanged().drop(1)
                .collect { if (started && video != null) readPlace(it) }
        }
        viewModelScope.launch { engine.recordingEnded.collect(::finishClip) }
    }

    /** Call before the first [onStart]. */
    fun startIn(mode: CaptureMode) = local.update { it.copy(mode = mode) }

    /** Like [startIn], but the user cannot switch to another mode. */
    fun useOnly(mode: CaptureMode) = local.update { it.copy(mode = mode, canChangeMode = false) }

    /** Drops the shots from this screen. The files stay where they are. */
    fun forgetShots() = local.update { it.copy(shots = emptyList()) }

    fun onStart() {
        started = true
        reopen()
    }

    fun onStop() {
        started = false
        cancelCountdown()
        opening?.cancel()
        local.update { it.copy(isOpen = false) }
        locating?.cancel()
        // A photo or clip must be finished even if this screen is gone for good.
        closing = viewModelScope.launch(start = CoroutineStart.UNDISPATCHED) {
            withContext(NonCancellable) {
                if (video != null) shot?.join() else finishPhoto()
                stopClip()
                engine.close(owner = this@CaptureViewModel)
            }
        }
    }

    /** Reopening or closing the camera would lose a photo that is on its way. A countdown is not waited for. */
    private suspend fun finishPhoto() {
        val photo = shot?.takeIf { local.value.countdown == null } ?: return
        withTimeoutOrNull(PHOTO_TIMEOUT_MS) { photo.join() }
    }

    private fun reopen() {
        val previousClose = closing
        opening?.cancel()
        local.update { it.copy(isOpen = false) }
        opening = viewModelScope.launch {
            // A late close must not shut the camera that is about to open.
            previousClose?.join()
            if (video == null) finishPhoto()
            val all = engine.lenses.first { it.isNotEmpty() }
            val facing = local.value.facing.takeIf { wanted -> all.any { it.facing == wanted } } ?: all.first().facing
            val choices = LensCatalog.choices(all, facing)
            val main = all.first { it.facing == facing }
            val choice = local.value.choice?.takeIf { it.lens.facing == facing && it.lens in all }
                ?: choices.first { it.lens == main && it.zoom == 1f }
            local.update {
                it.copy(
                    facing = facing,
                    choices = choices,
                    choice = choice,
                    canFlip = all.any { lens -> lens.facing == Facing.BACK } &&
                        all.any { lens -> lens.facing == Facing.FRONT },
                )
            }
            engine.update(local.value.controls)
            val current = settings.settings.first()
            val profile = if (local.value.mode == CaptureMode.VIDEO) VideoProfiles.closest(choice.lens.videoProfiles, current.video) else null
            video = profile
            readPlace(profile != null && current.wantsLocation)
            isScanning = local.value.mode == CaptureMode.SCAN && StreamPlanner.analysisSize(choice.lens) != null
            val mode = when {
                profile != null -> CaptureMode.VIDEO
                isScanning -> CaptureMode.SCAN
                else -> CaptureMode.PHOTO
            }
            engine.open(
                SessionConfig(choice.lens.id, mode, current.format, profile, current.stabilize),
                owner = this@CaptureViewModel,
            )
            local.update { it.copy(isOpen = true) }
        }
    }

    private val AppSettings.wantsLocation get() = privacy == PrivacyLevel.STANDARD && saveLocation

    /** A clip needs its location before it starts, so it is read when video mode opens. */
    private fun readPlace(wanted: Boolean) {
        locating?.cancel()
        place = null
        if (wanted) locating = viewModelScope.launch { place = location.current() }
    }

    /** Degrees clockwise from the phone's natural position: 0, 90, 180 or 270. */
    fun onDeviceRotation(degrees: Int) {
        deviceRotation = degrees
    }

    /** Null means the surface is gone. */
    fun onPreviewTarget(target: PreviewTarget?) {
        val previous = shown
        shown = target
        if (target != null) engine.attachPreview(target) else previous?.let(engine::detachPreview)
    }

    override fun onShutter() {
        if (engine.state.value is EngineState.Recording) {
            viewModelScope.launch { withContext(NonCancellable) { stopClip() } }
            return
        }
        if (shot?.isActive == true) {
            cancelCountdown()
            return
        }
        if (isScanning || !local.value.isOpen || engine.state.value != EngineState.Previewing) return
        val profile = video
        if (profile == null && saver.busy.value) return
        shot = viewModelScope.launch {
            val current = settings.settings.first()
            try {
                for (left in current.timerSeconds downTo 1) {
                    local.update { it.copy(countdown = left) }
                    delay(1_000)
                }
            } finally {
                local.update { it.copy(countdown = null) }
            }
            // Once the picture is being taken, leaving must not lose it.
            if (profile == null) withContext(NonCancellable) { takePhoto(current) } else startClip(current, profile)
        }
    }

    private suspend fun startClip(settings: AppSettings, profile: VideoProfile) {
        if (!videoSaver.hasSpaceFor(profile.bitRate)) return report(CaptureMessage.StorageFull)
        isStartingClip = true
        try {
            // Once the camera records, there must be a clip to finish.
            withContext(NonCancellable) { record(settings) }
        } finally {
            isStartingClip = false
        }
    }

    private suspend fun record(settings: AppSettings) {
        val media = try {
            videoSaver.begin(settings.privacy, settings.folderUri)
        } catch (_: IOException) {
            return report(CaptureMessage.SaveFailed)
        }
        val withAudio = microphone.isAllowed()
        try {
            media.descriptor.use { file ->
                val place = place.takeIf { settings.wantsLocation }
                engine.startRecording(RecordingTarget(file, deviceRotation, withAudio, place))
            }
        } catch (e: EngineException) {
            media.discard()
            // Without a reason the camera was only closing or switching.
            if (e.reason != null) report(CaptureMessage.RecordingFailed)
            return
        } catch (_: IOException) {
            media.discard()
            return report(CaptureMessage.SaveFailed)
        }
        clip = Clip(media, settings.privacy)
        clock = viewModelScope.launch { runClock() }
        if (!withAudio) report(CaptureMessage.RecordingWithoutSound)
    }

    private suspend fun runClock() {
        var recorded = Duration.ZERO
        engine.state.map { it == EngineState.Recording(paused = false) }.distinctUntilChanged().collectLatest { running ->
            if (!running) return@collectLatest
            val start = timeSource.markNow()
            try {
                while (true) {
                    val total = recorded + start.elapsedNow()
                    local.update { it.copy(recordedSeconds = total.inWholeSeconds.toInt()) }
                    delay(1_000 - total.inWholeMilliseconds % 1_000)
                }
            } finally {
                recorded += start.elapsedNow()
            }
        }
    }

    override fun onPause() {
        viewModelScope.launch {
            try {
                when (engine.state.value) {
                    EngineState.Recording(paused = false) -> engine.pauseRecording()
                    EngineState.Recording(paused = true) -> engine.resumeRecording()
                    else -> Unit
                }
            } catch (_: EngineException) {
                // The clip has just ended, which is reported separately.
            }
        }
    }

    private suspend fun stopClip() {
        if (engine.state.value !is EngineState.Recording) return
        val result = try {
            engine.stopRecording()
        } catch (_: EngineException) {
            // The clip has just ended, which is reported separately.
            return
        }
        finishClip(result)
    }

    private fun finishClip(result: RecordingResult) {
        val ended = clip ?: return
        clip = null
        clock?.cancel()
        local.update { it.copy(recordedSeconds = null) }
        // Started at once so that the saver owns the clip even if this screen goes away.
        viewModelScope.launch(start = CoroutineStart.UNDISPATCHED) {
            val saved = videoSaver.finish(ended.media, ended.privacy, result.hasContent)
            if (!result.hasContent) return@launch report(CaptureMessage.NothingRecorded)
            show(saved)
            if (saved !is SaveResult.Saved) return@launch
            when (result.cause) {
                StopCause.USER -> Unit
                StopCause.INTERRUPTED -> report(CaptureMessage.RecordingInterrupted)
                StopCause.NO_SPACE -> report(CaptureMessage.RecordingRanOutOfSpace)
            }
        }
    }

    private fun report(message: CaptureMessage) = local.update { it.copy(message = message) }

    /** While true, the camera must not be reopened. */
    private val isClipOpen get() = isStartingClip || clip != null || engine.state.value is EngineState.Recording

    override fun onMode(mode: CaptureMode) {
        if (isClipOpen || !local.value.canChangeMode || mode == local.value.mode) return
        cancelCountdown()
        local.update {
            // Outside photo mode, the light can only be on all the time.
            val flash = if (it.controls.flash == FlashMode.TORCH) FlashMode.TORCH else FlashMode.OFF
            it.copy(mode = mode, controls = it.controls.copy(flash = flash, focus = null))
        }
        reopen()
    }

    private suspend fun takePhoto(settings: AppSettings) {
        try {
            coroutineScope {
                val place = if (settings.wantsLocation) async { location.current() } else null
                val frame = engine.capture(StillRequest(deviceRotation))
                var handedOver = false
                try {
                    val job = photoJob(frame, settings, place?.await())
                    handedOver = true
                    // Started at once so that the saver owns the photo even if this screen goes away.
                    viewModelScope.launch(start = CoroutineStart.UNDISPATCHED) { show(saver.save(job)) }
                } finally {
                    if (!handedOver) frame.close()
                }
            }
        } catch (_: EngineException) {
            report(CaptureMessage.CaptureFailed)
        }
    }

    private fun photoJob(frame: CapturedFrame, settings: AppSettings, place: Location?) = PhotoJob(
        source = when (val data = requireNotNull(frame.photo)) {
            is ImageData.Jpeg -> PhotoSource.Jpeg(data.bytes).also { frame.close() }
            is ImageData.Yuv -> {
                val (y, u, v) = data.image.planes.map { YuvPlane(it.buffer, it.rowStride, it.pixelStride) }
                PhotoSource.Yuv(data.image.width, data.image.height, y, u, v, onClose = frame::close)
            }
        },
        rotation = frame.rotationDegrees,
        mirrored = frame.mirrored,
        metadata = metadataOf(frame.result, place),
        format = settings.format,
        quality = settings.quality,
        privacy = settings.privacy,
        folderUri = settings.folderUri,
    )

    private fun metadataOf(result: TotalCaptureResult?, place: Location?): PhotoMetadata {
        val boost = result?.get(CaptureResult.CONTROL_POST_RAW_SENSITIVITY_BOOST) ?: 100
        return PhotoMetadata(
            iso = result?.get(CaptureResult.SENSOR_SENSITIVITY)?.let { it * boost / 100 },
            exposureNs = result?.get(CaptureResult.SENSOR_EXPOSURE_TIME),
            aperture = result?.get(CaptureResult.LENS_APERTURE),
            focalLengthMm = result?.get(CaptureResult.LENS_FOCAL_LENGTH),
            takenAt = Instant.now(),
            location = place,
        )
    }

    private fun show(result: SaveResult) {
        when (result) {
            is SaveResult.Saved -> local.update {
                val message = if (result.usedFallbackFolder) CaptureMessage.UsedDefaultFolder else it.message
                it.copy(shots = it.shots + result.uri, message = message)
            }

            is SaveResult.StripFailed -> local.update { it.copy(uncleaned = it.uncleaned + result) }

            is SaveResult.Failed -> local.update {
                it.copy(message = if (result.outOfSpace) CaptureMessage.StorageFull else CaptureMessage.SaveFailed)
            }
        }
    }

    override fun onSaveAsIs() {
        val file = nextUncleaned() ?: return
        viewModelScope.launch(start = CoroutineStart.UNDISPATCHED) { show(file.retryAsIs()) }
    }

    override fun onDoNotSave() {
        val file = nextUncleaned() ?: return
        viewModelScope.launch(start = CoroutineStart.UNDISPATCHED) {
            withContext(NonCancellable) { file.discard() }
        }
    }

    private fun nextUncleaned(): SaveResult.StripFailed? {
        val file = local.value.uncleaned.firstOrNull() ?: return null
        local.update { it.copy(uncleaned = it.uncleaned - file) }
        return file
    }

    override fun onMessageShown() = local.update { it.copy(message = null) }

    private fun cancelCountdown() {
        if (local.value.countdown != null) shot?.cancel()
    }

    override fun onZoom(zoom: Float) = control { lens -> copy(zoom = zoom.coerceIn(lens.zoomMin, lens.zoomMax)) }

    override fun onExposure(evIndex: Int) = control { lens -> copy(evIndex = evIndex.coerceIn(lens.evMin, lens.evMax)) }

    override fun onFocus(point: FocusPoint) = control { copy(focus = point) }

    override fun onFlash(mode: FlashMode) = control { copy(flash = mode) }

    private fun control(change: CaptureControls.(LensCapabilities) -> CaptureControls) {
        val lens = local.value.choice?.lens ?: return
        local.update { it.copy(controls = it.controls.change(lens)) }
        engine.update(local.value.controls)
    }

    override fun onLens(choice: LensChoice) {
        if (choice.lens == local.value.choice?.lens) onZoom(choice.zoom) else switchTo(choice.lens.facing, choice)
    }

    override fun onFlipCamera() =
        switchTo(if (local.value.facing == Facing.FRONT) Facing.BACK else Facing.FRONT, choice = null)

    private fun switchTo(facing: Facing, choice: LensChoice?) {
        if (isClipOpen) return
        cancelCountdown()
        local.update {
            val controls = CaptureControls(zoom = choice?.zoom ?: 1f, flash = it.controls.flash)
            it.copy(facing = facing, choice = choice, controls = controls)
        }
        reopen()
    }

    override fun onTimer(seconds: Int) = change { it.copy(timerSeconds = seconds) }

    override fun onPrivacy(level: PrivacyLevel) = change { it.copy(privacy = level) }

    private fun change(edit: (AppSettings) -> AppSettings) {
        viewModelScope.launch { settings.update(edit) }
    }

    override fun onRetry() = reopen()

    private companion object {
        // Focusing, measuring the flash, a long exposure and the location together stay well below this.
        const val PHOTO_TIMEOUT_MS = 5_000L
    }
}
