// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.feature.capture

import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.location.Location
import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import io.github.loupgarou911xd.camera.core.camera.CameraEngine
import io.github.loupgarou911xd.camera.core.camera.CameraReadings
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
import io.github.loupgarou911xd.camera.core.camera.ManualControls
import io.github.loupgarou911xd.camera.core.camera.PreviewTarget
import io.github.loupgarou911xd.camera.core.camera.RecordingResult
import io.github.loupgarou911xd.camera.core.camera.RecordingTarget
import io.github.loupgarou911xd.camera.core.camera.SessionConfig
import io.github.loupgarou911xd.camera.core.camera.StillRequest
import io.github.loupgarou911xd.camera.core.camera.StopCause
import io.github.loupgarou911xd.camera.core.camera.StreamPlanner
import io.github.loupgarou911xd.camera.core.camera.VideoProfiles
import io.github.loupgarou911xd.camera.core.camera.limitedTo
import io.github.loupgarou911xd.camera.core.media.CameraRaw
import io.github.loupgarou911xd.camera.core.media.ImageEncoder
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
import io.github.loupgarou911xd.camera.core.settings.RawChoice
import io.github.loupgarou911xd.camera.core.settings.SettingsRepository
import io.github.loupgarou911xd.camera.core.settings.StillFormat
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
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filterNotNull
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

    /** The app was left for too long during a long exposure. */
    data object PhotoGivenUp : CaptureMessage
    data object PhotoMissing : CaptureMessage
    data object RawMissing : CaptureMessage
    data object NotStraightened : CaptureMessage
    data object SavedSmaller : CaptureMessage

    /** A message that only one part of the screen needs. */
    data class Note(@StringRes val text: Int, val args: List<Any> = emptyList()) : CaptureMessage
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
    val canUsePro: Boolean = false,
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
    /** How long the photo that is being taken is exposed, if that is long enough to notice. */
    val exposingNs: Long? = null,
    val isLocked: Boolean = false,
    val readings: CameraReadings? = null,
    val liveFrames: Boolean = false,
    val pro: ProState = ProState(),
    val aids: AidState = AidState(),
    val series: SeriesState = SeriesState(),
    val merge: MergeState = MergeState(),
    val panorama: PanoramaState = PanoramaState(),
) {
    val lastShot get() = shots.lastOrNull()
    val isRecording get() = engine is EngineState.Recording

    /** While true, the camera must stay as it is, so choices that would restart it are not offered. */
    val isOccupied
        get() = isRecording || series.isRunning || merge.isRunning || panorama.isRunning || exposingNs != null
}

/** Everything the controls on the capture screen can ask for. */
interface CaptureActions {
    val pro: ProActions
    val aids: AidActions
    val series: SeriesActions
    val merge: MergeActions
    val panorama: PanoramaActions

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
    encoder: ImageEncoder,
    host: SeriesHost,
    shotMerge: ShotMerge = MergedShots(),
    time: TimeSource = TimeSource.Monotonic,
    shotJoin: ShotJoin = JoinedShots(),
) : ViewModel(), CaptureActions {
    private data class Local(
        /** Whether the phone can tell how it is turned. */
        val sensesTurns: Boolean,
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
        val exposingNs: Long? = null,
        val isLocked: Boolean = false,
        /** Files that could not be cleaned. The user decides about each, oldest first. */
        val uncleaned: List<SaveResult.StripFailed> = emptyList(),
    ) {
        val canUsePro get() = canChangeMode && choice?.lens?.manualSensor == true

        val canTurn get() = canChangeMode && sensesTurns && choice?.lens?.canTurn == true

        val canRecord get() = choice?.lens?.videoProfiles.orEmpty().isNotEmpty()

        val canScan get() = choice?.lens?.let(StreamPlanner::analysisSize) != null

        /** The wanted mode, or Photo if the lens cannot do it. */
        val usedMode
            get() = when (mode) {
                CaptureMode.SCAN -> canScan
                CaptureMode.PHOTO -> true
                CaptureMode.PRO -> canUsePro
                CaptureMode.PANORAMA -> canTurn
                CaptureMode.VIDEO -> canRecord
            }.let { if (it) mode else CaptureMode.PHOTO }

        val setup get() = CameraSetup(usedMode, choice?.lens, controls, isOpen, isLocked, isForOtherApp = !canChangeMode)
    }

    private class Clip(val media: PendingMedia, val privacy: PrivacyLevel)

    internal var timeSource: TimeSource = TimeSource.Monotonic

    private val local = MutableStateFlow(Local(sensesTurns = host.turning != null))
    private var started = false
    private var opening: Job? = null
    private var closing: Job? = null
    private var shot: Job? = null
    private var shown: PreviewTarget? = null
    private var deviceRotation = 0

    /** What the open camera records, or null in photo mode. */
    private var video: VideoProfile? = null
    private var isScanning = false

    /** Whether the camera was opened to deliver shots for merging. */
    private var isForMerging = false

    /** What the camera was opened with. */
    private var frames = Frames.NONE
    private var clip: Clip? = null
    private var isStartingClip = false
    private var seriesTilt: Float? = null

    /** What a panorama holds the camera at. The user's own values stay as they are meanwhile. */
    private var held: ManualControls? = null
    private var clock: Job? = null
    private var place: Location? = null
    private var locating: Job? = null

    internal val context: ShotContext = Context(encoder, host, LiveFrames(engine, time))
    override val pro = ProController(context)
    override val aids = AidsController(context)
    override val series = SeriesController(context)
    override val merge = MergeController(context, shotMerge, time)
    override val panorama = PanoramaController(context, shotJoin)

    private val basicState: Flow<CaptureUiState> =
        combine(engine.state, engine.previewSize, saver.busy, settings.settings, local) { engine, size, busy, settings, local ->
            val mode = local.usedMode
            val isReady = local.isOpen && engine == EngineState.Previewing && when (mode) {
                CaptureMode.SCAN -> false
                CaptureMode.PHOTO, CaptureMode.PRO, CaptureMode.PANORAMA -> !busy
                CaptureMode.VIDEO -> true
            }
            CaptureUiState(
                engine = engine,
                previewSize = size,
                mode = mode,
                canScan = local.canScan,
                canRecord = local.canRecord,
                canUsePro = local.canUsePro,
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
                exposingNs = local.exposingNs,
                isLocked = local.isLocked,
            )
        }

    val state: StateFlow<CaptureUiState> =
        combine(
            basicState,
            pro.state,
            aids.state,
            combine(series.state, merge.state, panorama.state, ::Triple),
            combine(engine.readings, engine.liveFrames, ::Pair),
        ) { basic, pro, aids, (series, merge, panorama), (readings, liveFrames) ->
            basic.copy(
                pro = pro,
                aids = aids,
                series = series,
                merge = merge,
                panorama = panorama,
                readings = readings,
                liveFrames = liveFrames,
                // The shutter stops what is running, except for a panorama that is ending already.
                shutterEnabled = !panorama.isEnding &&
                    (basic.shutterEnabled || series.isRunning || merge.isRunning || panorama.isRunning),
            )
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), CaptureUiState())

    init {
        val isExposing = combine(local, series.state, merge.state, panorama.state) { local, series, merge, panorama ->
            local.exposingNs != null || series.isRunning || merge.isRunning || panorama.isRunning
        }
        viewModelScope.launch {
            // The camera must deliver different data for each of these.
            val wanted = settings.settings.map { listOf(it.format, it.video, it.stabilize, it.raw) }
            // A change in the middle of an exposure waits until it is over.
            combine(wanted, isExposing) { wanted, exposing -> wanted.takeIf { !exposing } }
                .filterNotNull().distinctUntilChanged().drop(1)
                .collect { if (started && !isClipOpen) reopen() }
        }
        viewModelScope.launch {
            combine(settings.settings.map { it.liveAids to it.merge }, isExposing) { wanted, exposing -> wanted.takeIf { !exposing } }
                .filterNotNull().distinctUntilChanged().drop(1)
                .collect { if (started && !isClipOpen && lacksFrames(settings.settings.first())) reopen() }
        }
        viewModelScope.launch {
            merge.state.map { it.isActive to it.isRunning }.distinctUntilChanged().collect { (isActive, isRunning) ->
                if (started && !isRunning && !isBusy && isActive != isForMerging) reopen()
            }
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

    /** Tells the parts of the screen that the phone may be in someone else's hands. */
    fun setLocked(locked: Boolean) = local.update { it.copy(isLocked = locked) }

    /** Drops the shots from this screen. The files stay where they are. */
    fun forgetShots() = local.update { it.copy(shots = emptyList()) }

    fun onStart() {
        started = true
        reopen()
    }

    fun onStop() {
        started = false
        cancelCountdown()
        series.stop()
        merge.stop()
        panorama.stop()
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
                    controls = it.controls.copy(manual = it.controls.manual.limitedTo(choice.lens)),
                )
            }
            sendControls()
            val current = settings.settings.first()
            val mode = local.value.usedMode
            val profile = if (mode == CaptureMode.VIDEO) VideoProfiles.closest(choice.lens.videoProfiles, current.video) else null
            video = profile
            readPlace(profile != null && current.wantsLocation)
            isScanning = mode == CaptureMode.SCAN
            isForMerging = merge.wantsMerging(current)
            frames = framesFor(current)
            engine.open(
                SessionConfig(
                    choice.lens.id,
                    mode,
                    current.format,
                    profile,
                    current.stabilize,
                    raw = if (mode == CaptureMode.PRO) current.raw else RawChoice.OFF,
                    liveFrames = frames != Frames.NONE,
                    liveFramesOptional = frames == Frames.OPTIONAL,
                    forMerging = isForMerging,
                ),
                owner = this@CaptureViewModel,
                controls = controlsToSend(),
            )
            local.update { it.copy(isOpen = true) }
        }
    }

    private enum class Frames { NONE, OPTIONAL, NEEDED }

    /** An aid that is on needs live frames. To notice strong contrast, no photo may get any worse. */
    private fun framesFor(settings: AppSettings): Frames {
        val setup = local.value.setup
        val lens = setup.lens
        return when {
            lens == null || !setup.mode.takesPhotos -> Frames.NONE
            settings.needsFrames(lens) -> Frames.NEEDED
            settings.merge.mayBeHdr && setup.canMerge -> Frames.OPTIONAL
            else -> Frames.NONE
        }
    }

    private fun lacksFrames(settings: AppSettings): Boolean {
        val wanted = framesFor(settings)
        val hasThem = wanted != Frames.NONE && frames != Frames.NONE && engine.liveFrames.value
        // For an aid, the photo may have given up its best form, which it gets back without one.
        val mayImprove = wanted == Frames.OPTIONAL && settings.format != StillFormat.JPEG && !engine.uncompressed.value
        return wanted != frames && (!hasThem || mayImprove)
    }

    private val AppSettings.liveAids get() = listOf(histogram, peaking, zebra)

    /** Without focus to adjust, there is nothing for peaking to show. */
    private fun AppSettings.needsFrames(lens: LensCapabilities) =
        histogram || zebra || peaking && lens.closestFocusDioptres > 0

    /** The next screen may have the camera already, for example if a turn ends late. Its controls stay as they are. */
    private fun sendControls() = engine.update(controlsToSend(), owner = this)

    /** Manual values are kept while another mode is in use, but only Pro applies them. */
    private fun controlsToSend(): CaptureControls {
        val (mode, _, controls) = local.value.setup
        return when (mode) {
            CaptureMode.PRO -> controls
            // The angle of view is known only without zoom, and the photos must be lit alike.
            CaptureMode.PANORAMA -> controls.copy(zoom = 1f, flash = FlashMode.OFF, manual = held ?: ManualControls())
            else -> controls.copy(manual = ManualControls())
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
        if (series.state.value.isRunning) return series.stop()
        if (merge.state.value.isRunning) return merge.stop()
        if (panorama.isRunning) return panorama.stop()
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
                // The moon may have lit up meanwhile, which restarts the camera. This still counts as the countdown.
                if (current.timerSeconds > 0) {
                    withTimeoutOrNull(OPENING_TIMEOUT_MS) {
                        combine(local, engine.state) { local, state -> local.isOpen && state == EngineState.Previewing }.first { it }
                    }
                }
            } finally {
                local.update { it.copy(countdown = null) }
            }
            // Once the picture is being taken, leaving must not lose it.
            when {
                profile != null -> startClip(current, profile)
                local.value.usedMode == CaptureMode.PRO && series.takesOver(current) ->
                    withContext(NonCancellable) { runSeries(current) }

                local.value.usedMode == CaptureMode.PANORAMA -> withContext(NonCancellable) { panorama.run() }

                else -> withContext(NonCancellable) {
                    val kind = merge.kindNow(current)
                    if (kind != null) merge.run(kind) else takePhoto(current)
                }
            }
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
    private val isBusy
        get() = isClipOpen || series.state.value.isRunning || merge.state.value.isRunning ||
            panorama.isRunning || local.value.exposingNs != null

    private val isClipOpen get() = isStartingClip || clip != null || engine.state.value is EngineState.Recording

    override fun onMode(mode: CaptureMode) {
        if (isBusy || !local.value.canChangeMode || mode == local.value.mode) return
        cancelCountdown()
        local.update {
            // Outside the photo modes, the light can only be on all the time.
            val fits = it.controls.flash == FlashMode.TORCH || it.mode.takesPhotos && mode.takesPhotos
            val flash = if (fits) it.controls.flash else FlashMode.OFF
            it.copy(mode = mode, controls = it.controls.copy(flash = flash, focus = null))
        }
        reopen()
    }

    /** Photos that belong together must be turned and cropped alike. */
    private suspend fun runSeries(settings: AppSettings) {
        seriesTilt = if (settings.autoLevel) aids.tiltForPhoto() else null
        series.run(settings)
    }

    private suspend fun takePhoto(settings: AppSettings, manual: ManualControls? = null, name: String? = null): Boolean {
        val setup = local.value.setup
        val exposure = if (setup.mode == CaptureMode.PRO) (manual ?: setup.controls.manual).exposure else null
        val exposingNs = exposure?.shutterNs?.takeIf { it >= LONG_EXPOSURE_NS }
        local.update { it.copy(exposingNs = exposingNs) }
        try {
            coroutineScope {
                val place = if (settings.wantsLocation) async { location.current() } else null
                val tilt = when {
                    series.state.value.isRunning -> seriesTilt
                    settings.autoLevel -> aids.tiltForPhoto()
                    else -> null
                }
                val frame = engine.capture(StillRequest(deviceRotation, manual))
                var handedOver = false
                try {
                    val job = photoJob(frame, settings, place?.await()).copy(tilt = tilt, name = name)
                    handedOver = true
                    // Started at once so that the saver owns the photo even if this screen goes away.
                    viewModelScope.launch(start = CoroutineStart.UNDISPATCHED) { saveShot(job, setup.wantsBoth(settings)) }
                } finally {
                    if (!handedOver) frame.close()
                }
            }
            return true
        } catch (_: EngineException) {
            val leftTooLong = exposingNs != null && !started
            report(if (leftTooLong) CaptureMessage.PhotoGivenUp else CaptureMessage.CaptureFailed)
            return false
        } finally {
            local.update { it.copy(exposingNs = null) }
        }
    }

    /** The camera can lose one of two pictures, which the saver has no way of knowing. */
    private suspend fun saveShot(job: PhotoJob, wantedBoth: Boolean): SaveResult {
        val lost = when {
            !wantedBoth || job.source is PhotoSource.Picture -> null
            job.raw == null -> SaveResult.Part.RAW
            job.source == null -> SaveResult.Part.PHOTO
            else -> null
        }
        val result = saver.save(job)
        return (if (result is SaveResult.Saved && lost != null) result.copy(missing = lost) else result).also(::show)
    }

    private fun CameraSetup.wantsBoth(settings: AppSettings) =
        settings.raw == RawChoice.WITH_PHOTO && mode == CaptureMode.PRO && lens?.rawSize != null

    private fun photoJob(frame: CapturedFrame, settings: AppSettings, place: Location?) = PhotoJob(
        source = when (val data = frame.photo) {
            null -> null
            is ImageData.Jpeg -> PhotoSource.Jpeg(data.bytes)
            is ImageData.Yuv -> {
                val (y, u, v) = data.planes.map { YuvPlane(it.buffer, it.rowStride, it.pixelStride) }
                PhotoSource.Yuv(data.image.width, data.image.height, y, u, v, onClose = data::close)
            }
        },
        raw = frame.raw?.let { CameraRaw(it.image, it.characteristics, it.result, onClose = it::close) },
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
                val message = when {
                    result.missing == SaveResult.Part.PHOTO -> CaptureMessage.PhotoMissing
                    result.missing == SaveResult.Part.RAW -> CaptureMessage.RawMissing
                    result.isReduced -> CaptureMessage.SavedSmaller
                    result.usedFallbackFolder -> CaptureMessage.UsedDefaultFolder
                    result.leftTilted -> CaptureMessage.NotStraightened
                    else -> it.message
                }
                // One half of a pair may have been shown already.
                it.copy(shots = it.shots - result.uri + result.uri, message = message)
            }

            is SaveResult.StripFailed -> local.update {
                it.copy(uncleaned = it.uncleaned + result, shots = it.shots + listOfNotNull(result.saved?.uri))
            }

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

    override fun onZoom(zoom: Float) = userControl { lens ->
        if (local.value.usedMode == CaptureMode.PANORAMA) this else copy(zoom = zoom.coerceIn(lens.zoomMin, lens.zoomMax))
    }

    override fun onExposure(evIndex: Int) = userControl { lens ->
        // An exposure that is set by hand has no brightness to correct.
        val isManual = local.value.usedMode == CaptureMode.PRO && manual.exposure != null
        if (isManual) this else copy(evIndex = evIndex.coerceIn(lens.evMin, lens.evMax))
    }

    override fun onFocus(point: FocusPoint) = userControl { copy(focus = point) }

    override fun onFlash(mode: FlashMode) = userControl { copy(flash = mode) }

    /** The shots of a night photo or a panorama must be alike, and the photos of a series must differ only in what the series changes. */
    private fun userControl(change: CaptureControls.(LensCapabilities) -> CaptureControls) {
        if (!series.state.value.isRunning && !merge.state.value.isRunning && !panorama.isRunning) control(change)
    }

    private fun control(change: CaptureControls.(LensCapabilities) -> CaptureControls) {
        val lens = local.value.choice?.lens ?: return
        local.update { it.copy(controls = it.controls.change(lens)) }
        sendControls()
    }

    override fun onLens(choice: LensChoice) {
        if (choice.lens == local.value.choice?.lens) onZoom(choice.zoom) else switchTo(choice.lens.facing, choice)
    }

    override fun onFlipCamera() =
        switchTo(if (local.value.facing == Facing.FRONT) Facing.BACK else Facing.FRONT, choice = null)

    private fun switchTo(facing: Facing, choice: LensChoice?) {
        if (isBusy) return
        cancelCountdown()
        local.update {
            // The new lens limits the manual values once it is known.
            val controls = CaptureControls(choice?.zoom ?: 1f, it.controls.flash, manual = it.controls.manual)
            it.copy(facing = facing, choice = choice, controls = controls)
        }
        reopen()
    }

    override fun onTimer(seconds: Int) = change { it.copy(timerSeconds = seconds) }

    override fun onPrivacy(level: PrivacyLevel) = change { it.copy(privacy = level) }

    private fun change(edit: (AppSettings) -> AppSettings) {
        if (panorama.isRunning) return
        viewModelScope.launch { settings.update(edit) }
    }

    override fun onRetry() = reopen()

    /** What the parts of the screen get to use. */
    private inner class Context(
        override val encoder: ImageEncoder,
        override val host: SeriesHost,
        override val liveFrames: LiveFrames,
    ) : ShotContext {
        override val scope get() = viewModelScope
        override val engine get() = this@CaptureViewModel.engine
        override val settings get() = this@CaptureViewModel.settings
        override val camera get() = local.value.setup
        override val deviceRotation get() = this@CaptureViewModel.deviceRotation

        override fun tiltForPhoto() = aids.tiltForPhoto()

        override val cameras = local.map { it.setup }.distinctUntilChanged()

        override fun setControls(change: CaptureControls.() -> CaptureControls) = control { lens ->
            change().let { it.copy(manual = it.manual.limitedTo(lens)) }
        }

        override fun hold(manual: ManualControls?) {
            if (held == manual) return
            held = manual
            sendControls()
        }

        override suspend fun shoot(manual: ManualControls?, name: ((PrivacyLevel) -> String)?): Boolean {
            saver.busy.first { !it }
            val current = settings.settings.first()
            return takePhoto(current, manual, name?.invoke(current.privacy))
        }

        override suspend fun jobFor(frame: CapturedFrame, name: String?): PhotoJob {
            val current = settings.settings.first()
            val place = if (current.wantsLocation) location.current() else null
            return photoJob(frame, current, place).copy(name = name)
        }

        override suspend fun save(job: PhotoJob) = saveShot(job, camera.wantsBoth(settings.settings.first()))

        override fun report(message: CaptureMessage) = this@CaptureViewModel.report(message)
    }

    private companion object {
        // Focusing, measuring the flash and the location stay well below this. An exposure may not.
        const val PHOTO_TIMEOUT_MS = 10_000L
        const val OPENING_TIMEOUT_MS = 5_000L
        const val LONG_EXPOSURE_NS = 1_000_000_000L
    }
}
