// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.feature.capture

import io.github.loupgarou911xd.camera.core.camera.FlashMode
import io.github.loupgarou911xd.camera.core.camera.LensCapabilities
import io.github.loupgarou911xd.camera.core.media.FileNamer
import io.github.loupgarou911xd.camera.core.settings.AppSettings
import io.github.loupgarou911xd.camera.core.settings.PrivacyLevel
import io.github.loupgarou911xd.camera.core.settings.SeriesKind
import java.time.Clock
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class SeriesProgress(val done: Int, val total: Int)

data class SeriesState(
    val isRunning: Boolean = false,
    /** The photo in progress is finished first. */
    val isStopping: Boolean = false,
    val progress: SeriesProgress? = null,
    /** Where a focus series begins and ends, in dioptres. Null means as close or as far as the lens allows. */
    val near: Float? = null,
    val far: Float? = null,
)

/** Everything the setup of a series can ask for. */
interface SeriesActions {
    fun onSetup(change: (AppSettings) -> AppSettings) = Unit

    /** Focus as it is now becomes the near or far end of a focus series. */
    fun onNear() = Unit
    fun onFar() = Unit
}

class SeriesController(private val context: ShotContext) : SeriesActions {
    private val _state = MutableStateFlow(SeriesState())
    val state: StateFlow<SeriesState> = _state.asStateFlow()

    /** Whether the shutter starts a series instead of taking one photo. */
    fun takesOver(settings: AppSettings): Boolean = settings.seriesOn(context.camera.lens) != SeriesKind.OFF

    /** Runs the whole series. It is never cancelled: [stop] ends it, and what was taken is kept. */
    suspend fun run(settings: AppSettings) {
        val before = context.camera.controls
        _state.update { it.copy(isRunning = true) }
        try {
            context.setControls { copy(flash = FlashMode.OFF, focus = null) }
            // Without its light, the camera has to measure the scene again.
            if (before.flash == FlashMode.TORCH && before.manual.exposure == null) delay(MEASURING_MS)
            bracket(settings)
        } finally {
            context.setControls { before }
            _state.update { it.copy(isRunning = false, isStopping = false, progress = null) }
        }
    }

    private suspend fun bracket(settings: AppSettings) {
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
            val name = names.name(context.settings.settings.first().privacy, taken + 1)
            if (context.shoot(photos[taken], name)) taken++ else failed = true
        }
        if (taken == photos.size) return
        val text = if (failed && !state.value.isStopping) R.string.series_failed else R.string.series_stopped
        context.report(CaptureMessage.Note(text, listOf(taken, photos.size)))
    }

    /** Does nothing if no series is running. */
    fun stop() = _state.update { if (it.isRunning) it.copy(isStopping = true) else it }

    override fun onSetup(change: (AppSettings) -> AppSettings) {
        context.scope.launch { context.settings.update(change) }
    }

    override fun onNear() = _state.update { it.copy(near = focusNow() ?: it.near) }

    override fun onFar() = _state.update { it.copy(far = focusNow() ?: it.far) }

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
        SeriesKind.STAR_TRAILS -> false
    }
}

/** The chosen series, or none if [lens] cannot do it. */
internal fun AppSettings.seriesOn(lens: LensCapabilities?): SeriesKind =
    series.takeIf { lens != null && it in seriesKinds(lens) } ?: SeriesKind.OFF
