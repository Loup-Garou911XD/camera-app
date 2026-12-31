// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.feature.capture

import io.github.loupgarou911xd.camera.core.camera.CaptureControls
import io.github.loupgarou911xd.camera.core.camera.CaptureMode
import io.github.loupgarou911xd.camera.core.camera.FlashMode
import io.github.loupgarou911xd.camera.core.camera.LensCapabilities
import io.github.loupgarou911xd.camera.core.camera.ManualControls
import io.github.loupgarou911xd.camera.core.camera.StillRequest
import io.github.loupgarou911xd.camera.core.media.FileNamer
import io.github.loupgarou911xd.camera.core.media.PhotoJob
import io.github.loupgarou911xd.camera.core.media.SaveResult
import io.github.loupgarou911xd.camera.core.settings.AppSettings
import io.github.loupgarou911xd.camera.core.settings.PrivacyLevel
import io.github.loupgarou911xd.camera.core.settings.RawChoice
import io.github.loupgarou911xd.camera.core.settings.SeriesKind
import java.time.Clock
import kotlin.time.TimeSource
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class SeriesProgress(val done: Int, val total: Int)

data class SeriesState(
    val isRunning: Boolean = false,
    /** The photo in progress is finished first. */
    val isStopping: Boolean = false,
    val progress: SeriesProgress? = null,
    /** Where a focus series begins and ends, in dioptres. Null means as close or as far as the lens allows. */
    val near: Float? = null,
    val far: Float? = null,
    val trail: TrailProgress? = null,
    /** Star trails start only once the user accepts these. */
    val question: List<TrailWarning> = emptyList(),
    /** An earlier series was cut short, and its picture can still be saved. */
    val hasLeftover: Boolean = false,
)

/** Everything the setup of a series can ask for. */
interface SeriesActions {
    fun onSetup(change: (AppSettings) -> AppSettings) = Unit

    /** Focus as it is now becomes the near or far end of a focus series. */
    fun onNear() = Unit
    fun onFar() = Unit

    /** How the phone is held, as in [CaptureViewModel.onDeviceRotation]. */
    fun onRotation(degrees: Int) = Unit

    /** Answers [SeriesState.question]. */
    fun onAnswer(start: Boolean) = Unit

    /** Saves or deletes what an earlier series left behind. */
    fun onLeftover(save: Boolean) = Unit
}

class SeriesController internal constructor(
    private val context: ShotContext,
    private val store: TrailStore,
    private val time: TimeSource,
) : SeriesActions {
    constructor(context: ShotContext) :
        this(context, StackedTrails(context.encoder, context.host.folder), TimeSource.Monotonic)

    private val _state = MutableStateFlow(SeriesState())
    val state: StateFlow<SeriesState> = _state.asStateFlow()

    private var rotation = 0
    private var trails: StarTrails? = null
    private var answer: CompletableDeferred<Boolean>? = null
    private var leftover: TrailLeftover? = null

    init {
        context.scope.launch { prepareDial() }
        context.scope.launch { findLeftover() }
    }

    /** Star trails need other values than most photos, so the dial gets its own back afterwards. */
    private suspend fun prepareDial() {
        var before: ManualControls? = null
        val kinds = context.settings.settings.map { it.series }.distinctUntilChanged()
        combine(context.cameras, kinds, ::Pair).collect { (camera, kind) ->
            val lens = camera.lens ?: return@collect
            val wanted = kind == SeriesKind.STAR_TRAILS && kind in seriesKinds(lens)
            val earlier = before
            if (wanted && earlier == null && camera.mode == CaptureMode.PRO) {
                before = context.camera.controls.manual
                context.setControls { copy(manual = trailStart(manual, lens)) }
            } else if (!wanted && earlier != null) {
                before = null
                context.setControls { copy(manual = earlier) }
            }
        }
    }

    /** By the time the camera is open, it is known whether the phone is locked. */
    private suspend fun findLeftover() {
        if (context.cameras.first { it.isOpen }.isLocked) return
        leftover = store.leftover()
        _state.update { it.copy(hasLeftover = leftover != null) }
    }

    /** Whether the shutter starts a series instead of taking one photo. */
    fun takesOver(settings: AppSettings): Boolean = settings.seriesOn(context.camera.lens) != SeriesKind.OFF

    /** Runs the whole series. It is never cancelled: [stop] ends it, and what was taken is kept. */
    suspend fun run(settings: AppSettings) {
        _state.update { it.copy(isRunning = true) }
        try {
            if (settings.seriesOn(context.camera.lens) == SeriesKind.STAR_TRAILS) starTrails(settings) else bracket(settings)
        } finally {
            _state.update { it.copy(isRunning = false, isStopping = false, progress = null, trail = null) }
        }
    }

    /** Flash is off meanwhile. Whatever [block] sets is undone. */
    private suspend fun withOwnControls(block: suspend (before: CaptureControls) -> Unit) {
        val before = context.camera.controls
        context.setControls { copy(flash = FlashMode.OFF, focus = null) }
        try {
            block(before)
        } finally {
            context.setControls { before }
        }
    }

    private suspend fun starTrails(settings: AppSettings) {
        val lens = context.camera.lens ?: return
        if (settings.raw == RawChoice.ONLY && lens.raw) return context.report(CaptureMessage.Note(R.string.trails_need_photo))
        val manual = context.camera.controls.manual
        val exposure = manual.exposure ?: trailStart(manual, lens).exposure!!
        val warnings = trailWarnings(settings, lens, exposure.shutterNs, context.host)
        if (warnings.isNotEmpty() && !isAccepted(warnings)) return
        withOwnControls {
            val fixed = SeriesPlanner.fixed(manual.copy(exposure = exposure), context.engine.readings.value, lens)
            context.setControls { copy(manual = fixed!!) }
            val run = StarTrails(
                context, settings, store.begin(), time,
                onProgress = { progress -> _state.update { it.copy(trail = progress) } },
                onEnding = { _state.update { it.copy(isStopping = true) } },
            )
            trails = run
            try {
                run.run(StillRequest(rotation, fixed))
            } finally {
                trails = null
            }
        }
    }

    private suspend fun isAccepted(warnings: List<TrailWarning>): Boolean {
        val waiting = CompletableDeferred<Boolean>()
        answer = waiting
        _state.update { it.copy(question = warnings) }
        try {
            return waiting.await()
        } finally {
            answer = null
            _state.update { it.copy(question = emptyList()) }
        }
    }

    private suspend fun bracket(settings: AppSettings) = withOwnControls { before ->
        // Without its light, the camera has to measure the scene again.
        if (before.flash == FlashMode.TORCH && before.manual.exposure == null) delay(MEASURING_MS)
        takePhotos(settings)
    }

    private suspend fun takePhotos(settings: AppSettings) {
        val lens = context.camera.lens ?: return
        val fixed = SeriesPlanner.fixed(context.camera.controls.manual, context.engine.readings.value, lens)
            ?: return context.report(CaptureMessage.Note(R.string.series_not_ready))
        // The preview then shows what the series will look like, and focus stays where it is.
        context.setControls { copy(manual = fixed) }
        val photos = SeriesPlanner.photos(settings, fixed, lens, state.value)
        val names = SeriesNames()
        var taken = 0
        var failed = false
        while (taken < photos.size && !failed && !state.value.isStopping) {
            _state.update { it.copy(progress = SeriesProgress(taken, photos.size)) }
            // The lens needs time to move, so the preview goes there first. The engine waits until it has arrived.
            if (photos[taken].focusDioptres != fixed.focusDioptres || taken > 0) {
                context.setControls { copy(manual = manual.copy(focusDioptres = photos[taken].focusDioptres)) }
            }
            val number = taken + 1
            if (context.shoot(photos[taken]) { names.name(it, number) }) taken++ else failed = true
        }
        if (taken == photos.size) return
        val text = if (failed && !state.value.isStopping) R.string.series_failed else R.string.series_stopped
        context.report(CaptureMessage.Note(text, listOf(taken, photos.size)))
    }

    /** Does nothing if no series is running. */
    fun stop() {
        _state.update { if (it.isRunning) it.copy(isStopping = true) else it }
        answer?.complete(false)
        trails?.stop()
    }

    override fun onSetup(change: (AppSettings) -> AppSettings) {
        context.scope.launch { context.settings.update(change) }
    }

    override fun onNear() = _state.update { it.copy(near = focusNow() ?: it.near) }

    override fun onFar() = _state.update { it.copy(far = focusNow() ?: it.far) }

    override fun onRotation(degrees: Int) {
        rotation = degrees
    }

    override fun onAnswer(start: Boolean) {
        answer?.complete(start)
    }

    override fun onLeftover(save: Boolean) {
        val found = leftover ?: return
        leftover = null
        _state.update { it.copy(hasLeftover = false) }
        // The picture must not get lost if this screen goes away now.
        context.scope.launch { withContext(NonCancellable) { if (!save || isSaved(found)) found.discard() } }
    }

    /** Also true if there is nothing to save. */
    private suspend fun isSaved(found: TrailLeftover): Boolean {
        val source = found.take()
        if (source == null) {
            context.report(CaptureMessage.SaveFailed)
            return true
        }
        val settings = context.settings.settings.first()
        val job = PhotoJob(
            source,
            rotation = 0,
            mirrored = false,
            // Nothing is known about the shots any more.
            metadata = null,
            settings.format,
            settings.quality,
            settings.privacy,
            settings.folderUri,
        )
        return context.save(job) is SaveResult.Saved
    }

    private fun focusNow() = context.camera.controls.manual.focusDioptres ?: context.engine.readings.value?.focusDioptres

    private companion object {
        const val MEASURING_MS = 1_000L
    }
}

/** Gives the files of one series a common base. A base that shows the time is not used for private photos. */
internal class SeriesNames(private val namer: FileNamer = FileNamer(Clock.systemDefaultZone())) {
    private val bases = mutableMapOf<PrivacyLevel, String>()

    fun base(privacy: PrivacyLevel) = bases.getOrPut(privacy) { namer.name(privacy, video = false) }

    fun name(privacy: PrivacyLevel, index: Int) = FileNamer.numbered(base(privacy), index)
}

/** What [lens] can do, in the order it is offered. */
internal fun seriesKinds(lens: LensCapabilities): List<SeriesKind> = SeriesKind.entries.filter {
    when (it) {
        SeriesKind.OFF -> true
        SeriesKind.EXPOSURE -> lens.manualSensor
        SeriesKind.FOCUS -> lens.manualSensor && lens.closestFocusDioptres > 0
        SeriesKind.STAR_TRAILS -> lens.manualSensor && lens.shutterMaxNs >= SHORTEST_TRAIL_LIMIT_NS
    }
}

/** The chosen series, or none if [lens] cannot do it. */
internal fun AppSettings.seriesOn(lens: LensCapabilities?): SeriesKind =
    series.takeIf { lens != null && it in seriesKinds(lens) } ?: SeriesKind.OFF
