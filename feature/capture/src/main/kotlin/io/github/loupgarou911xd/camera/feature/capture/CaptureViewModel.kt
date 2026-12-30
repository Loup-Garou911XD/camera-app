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
import io.github.loupgarou911xd.camera.core.camera.SessionConfig
import io.github.loupgarou911xd.camera.core.camera.StillRequest
import io.github.loupgarou911xd.camera.core.media.PhotoJob
import io.github.loupgarou911xd.camera.core.media.PhotoMetadata
import io.github.loupgarou911xd.camera.core.media.PhotoSaver
import io.github.loupgarou911xd.camera.core.media.PhotoSource
import io.github.loupgarou911xd.camera.core.media.SaveResult
import io.github.loupgarou911xd.camera.core.media.YuvPlane
import io.github.loupgarou911xd.camera.core.settings.AppSettings
import io.github.loupgarou911xd.camera.core.settings.PixelSize
import io.github.loupgarou911xd.camera.core.settings.PrivacyLevel
import io.github.loupgarou911xd.camera.core.settings.SettingsRepository
import java.time.Instant
import javax.inject.Inject
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

sealed interface CaptureMessage {
    /** The user may still save the photo with its details by choosing [CaptureActions.onSaveAsIs]. */
    data object CannotRemoveDetails : CaptureMessage
    data object StorageFull : CaptureMessage
    data object SaveFailed : CaptureMessage
    data object CaptureFailed : CaptureMessage
    data object UsedDefaultFolder : CaptureMessage
}

data class CaptureUiState(
    val engine: EngineState = EngineState.Closed,
    val previewSize: PixelSize? = null,
    val lens: LensCapabilities? = null,
    val choices: List<LensChoice> = emptyList(),
    val canFlip: Boolean = false,
    val controls: CaptureControls = CaptureControls(),
    val countdown: Int? = null,
    val shutterEnabled: Boolean = false,
    val settings: AppSettings = AppSettings(),
    val lastShot: String? = null,
    val message: CaptureMessage? = null,
)

/** Everything the controls on the capture screen can ask for. */
interface CaptureActions {
    fun onShutter()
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
}

@HiltViewModel
class CaptureViewModel @Inject constructor(
    private val engine: CameraEngine,
    private val saver: PhotoSaver,
    private val settings: SettingsRepository,
    private val location: LocationSource,
) : ViewModel(), CaptureActions {
    private data class Local(
        val facing: Facing = Facing.BACK,
        val choice: LensChoice? = null,
        val choices: List<LensChoice> = emptyList(),
        val canFlip: Boolean = false,
        val controls: CaptureControls = CaptureControls(),
        val countdown: Int? = null,
        val lastShot: String? = null,
        val message: CaptureMessage? = null,
    )

    private val local = MutableStateFlow(Local())
    private var started = false
    private var opening: Job? = null
    private var closing: Job? = null
    private var shot: Job? = null
    private var saveAsIs: (suspend () -> SaveResult)? = null
    private var deviceRotation = 0

    val state: StateFlow<CaptureUiState> =
        combine(engine.state, engine.previewSize, saver.busy, settings.settings, local) { engine, size, busy, settings, local ->
            CaptureUiState(
                engine = engine,
                previewSize = size,
                lens = local.choice?.lens,
                choices = local.choices,
                canFlip = local.canFlip,
                controls = local.controls,
                countdown = local.countdown,
                shutterEnabled = engine == EngineState.Previewing && !busy,
                settings = settings,
                lastShot = local.lastShot,
                message = local.message,
            )
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), CaptureUiState())

    init {
        viewModelScope.launch {
            // The camera must deliver different data for each format.
            settings.settings.map { it.format }.distinctUntilChanged().drop(1).collect { if (started) reopen() }
        }
    }

    fun onStart() {
        started = true
        reopen()
    }

    fun onStop() {
        started = false
        cancelCountdown()
        opening?.cancel()
        closing = viewModelScope.launch { engine.close() }
    }

    private fun reopen() {
        val previousClose = closing
        opening?.cancel()
        opening = viewModelScope.launch {
            // A late close must not shut the camera that is about to open.
            previousClose?.join()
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
            engine.open(SessionConfig(choice.lens.id, CaptureMode.PHOTO, settings.settings.first().format, video = null))
        }
    }

    /** Degrees clockwise from the phone's natural position: 0, 90, 180 or 270. */
    fun onDeviceRotation(degrees: Int) {
        deviceRotation = degrees
    }

    fun onPreviewTarget(target: PreviewTarget?) = engine.attachPreview(target)

    override fun onShutter() {
        if (shot?.isActive == true) {
            cancelCountdown()
            return
        }
        if (opening?.isActive == true || engine.state.value != EngineState.Previewing || saver.busy.value) return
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
            takePhoto(current)
        }
    }

    private suspend fun takePhoto(settings: AppSettings) {
        val wantsLocation = settings.privacy == PrivacyLevel.STANDARD && settings.saveLocation
        try {
            coroutineScope {
                val place = if (wantsLocation) async { location.current() } else null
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
        } catch (e: EngineException) {
            // Without a reason the camera was only closing or switching.
            if (e.reason != null) local.update { it.copy(message = CaptureMessage.CaptureFailed) }
        }
    }

    private fun photoJob(frame: CapturedFrame, settings: AppSettings, place: Location?) = PhotoJob(
        source = when (val data = frame.image) {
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
                it.copy(lastShot = result.uri, message = message)
            }

            is SaveResult.StripFailed -> {
                saveAsIs = result.retryAsIs
                local.update { it.copy(message = CaptureMessage.CannotRemoveDetails) }
            }

            is SaveResult.Failed -> local.update {
                it.copy(message = if (result.outOfSpace) CaptureMessage.StorageFull else CaptureMessage.SaveFailed)
            }
        }
    }

    override fun onSaveAsIs() {
        val save = saveAsIs ?: return
        onMessageShown()
        viewModelScope.launch(start = CoroutineStart.UNDISPATCHED) { show(save()) }
    }

    override fun onMessageShown() {
        saveAsIs = null
        local.update { it.copy(message = null) }
    }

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
}
