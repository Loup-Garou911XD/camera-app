// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.feature.capture

import io.github.loupgarou911xd.camera.core.camera.CameraReadings
import io.github.loupgarou911xd.camera.core.camera.CaptureControls
import io.github.loupgarou911xd.camera.core.camera.CaptureMode
import io.github.loupgarou911xd.camera.core.camera.ExposureSteps
import io.github.loupgarou911xd.camera.core.camera.FlashMode
import io.github.loupgarou911xd.camera.core.camera.LensCapabilities
import io.github.loupgarou911xd.camera.core.camera.ManualControls
import io.github.loupgarou911xd.camera.core.camera.ManualExposure
import io.github.loupgarou911xd.camera.core.camera.TEMPERATURES
import io.github.loupgarou911xd.camera.core.camera.WhiteBalance
import io.github.loupgarou911xd.camera.core.settings.AppSettings
import io.github.loupgarou911xd.camera.core.settings.RawChoice
import java.text.NumberFormat
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** What the dial changes. */
enum class ProTab { BRIGHTNESS, ISO, SHUTTER, FOCUS, WHITE_BALANCE }

data class ProState(
    val open: Boolean = false,
    val tab: ProTab = ProTab.BRIGHTNESS,
    /** What the lens and the current values allow. */
    val tabs: List<ProTab> = ProTab.entries,
    /** From 0, as close as possible, to 1, far away. Null while the camera focuses. */
    val focusPosition: Float? = null,
)

/** The dial actions apply to the tab that is shown. */
interface ProActions {
    fun onOpen(open: Boolean) = Unit
    fun onTab(tab: ProTab) = Unit
    fun onStep(steps: Int) = Unit

    /** [position] is from 0 to 1. */
    fun onSlide(position: Float) = Unit

    /** Hands the value back to the camera. */
    fun onAuto() = Unit
    fun onWhiteBalance(balance: WhiteBalance) = Unit
    fun onRaw(choice: RawChoice) = Unit

    /** The user has read what a RAW file gives away. */
    fun onRawExplained() = Unit
}

class ProController(private val context: ShotContext) : ProActions {
    private data class Panel(val open: Boolean = false, val tab: ProTab = ProTab.BRIGHTNESS)

    private val panel = MutableStateFlow(Panel())

    val state: StateFlow<ProState> = combine(panel, context.cameras, ::stateOf)
        .stateIn(context.scope, SharingStarted.Eagerly, stateOf(panel.value, context.camera))

    init {
        context.scope.launch { context.cameras.collect(::endAutomaticFlash) }
    }

    private fun stateOf(panel: Panel, camera: CameraSetup): ProState {
        val lens = camera.lens ?: return ProState(panel.open)
        val tabs = tabsFor(lens, camera.controls)
        return ProState(
            open = panel.open,
            tab = panel.tab.takeIf { it in tabs } ?: tabs.first(),
            tabs = tabs,
            focusPosition = camera.controls.manual.focusDioptres?.let { focusPosition(it, lens) },
        )
    }

    /** There is nothing to measure for an exposure that is set by hand. */
    private fun endAutomaticFlash(camera: CameraSetup) {
        val controls = camera.controls
        if (camera.mode != CaptureMode.PRO || controls.manual.exposure == null || controls.flash != FlashMode.AUTO) return
        context.setControls { copy(flash = FlashMode.OFF) }
    }

    private val tab get() = stateOf(panel.value, context.camera).tab

    override fun onOpen(open: Boolean) = panel.update { it.copy(open = open) }

    override fun onTab(tab: ProTab) = panel.update { it.copy(tab = tab) }

    override fun onStep(steps: Int) = turn { step(steps) }

    override fun onSlide(position: Float) = turn { slide(position.coerceIn(0f, 1f)) }

    private fun turn(change: Dial.() -> CaptureControls) {
        val lens = context.camera.lens ?: return
        val dial = dialFor(tab, lens, context.camera.controls, context.engine.readings.value) ?: return
        val changed = dial.change()
        context.setControls { changed }
    }

    override fun onAuto() {
        val tab = tab
        context.setControls {
            when (tab) {
                ProTab.BRIGHTNESS -> copy(evIndex = 0)
                ProTab.ISO, ProTab.SHUTTER -> withManual { copy(exposure = null) }
                ProTab.FOCUS -> withManual { copy(focusDioptres = null) }
                ProTab.WHITE_BALANCE -> withManual { copy(whiteBalance = WhiteBalance.Auto) }
            }
        }
    }

    override fun onWhiteBalance(balance: WhiteBalance) =
        context.setControls { withManual { copy(whiteBalance = balance) } }

    override fun onRaw(choice: RawChoice) = change { it.copy(raw = choice) }

    override fun onRawExplained() = change { it.copy(rawExplained = true) }

    private fun change(edit: (AppSettings) -> AppSettings) {
        context.scope.launch { context.settings.update(edit) }
    }
}

private fun tabsFor(lens: LensCapabilities, controls: CaptureControls) = ProTab.entries.filter {
    when (it) {
        ProTab.BRIGHTNESS -> controls.manual.exposure == null && lens.evMax > lens.evMin
        ProTab.FOCUS -> lens.closestFocusDioptres > 0
        ProTab.ISO, ProTab.SHUTTER, ProTab.WHITE_BALANCE -> true
    }
}

/** One value as a dial: where it stands, and what the controls become when it is turned. */
internal class Dial(
    /** From 0 to 1. */
    val position: Float,
    val step: (Int) -> CaptureControls,
    val slide: (Float) -> CaptureControls,
)

/** Null if the lens has nothing to turn there. Values the user has not set start where the camera is. */
internal fun dialFor(tab: ProTab, lens: LensCapabilities, controls: CaptureControls, readings: CameraReadings?): Dial? {
    val exposure = controls.manual.exposure ?: startingExposure(lens, readings)
    return when (tab) {
        ProTab.BRIGHTNESS -> {
            val steps = (lens.evMin..lens.evMax).toList()
            listDial(steps, steps.indexOf(controls.evIndex).coerceAtLeast(0)) { controls.copy(evIndex = it) }
        }

        ProTab.ISO -> {
            val steps = ExposureSteps.iso(lens)
            listDial(steps, nearest(steps, exposure.iso)) {
                controls.withManual { copy(exposure = exposure.copy(iso = it)) }
            }
        }

        ProTab.SHUTTER -> {
            val steps = ExposureSteps.shutter(lens)
            listDial(steps, nearest(steps, exposure.shutterNs)) {
                controls.withManual { copy(exposure = exposure.copy(shutterNs = it)) }
            }
        }

        ProTab.FOCUS -> {
            if (lens.closestFocusDioptres <= 0) return null
            val position = focusPosition(controls.manual.focusDioptres ?: readings?.focusDioptres ?: 0f, lens)
            val slide = { to: Float ->
                controls.withManual { copy(focusDioptres = (1 - to) * lens.closestFocusDioptres) }
            }
            Dial(position, step = { slide((position + it * FOCUS_STEP).coerceIn(0f, 1f)) }, slide)
        }

        ProTab.WHITE_BALANCE -> {
            if (!lens.canSetTemperature) return null
            val steps = (TEMPERATURES step 100).toList()
            listDial(steps, nearest(steps, controls.manual.whiteBalance.kelvin)) {
                controls.withManual { copy(whiteBalance = WhiteBalance.Temperature(it)) }
            }
        }
    }
}

private fun <T> listDial(steps: List<T>, index: Int, set: (T) -> CaptureControls) = Dial(
    position = if (steps.size > 1) index.toFloat() / steps.lastIndex else 0f,
    step = { set(steps[(index + it).coerceIn(steps.indices)]) },
    slide = { set(steps[(it * steps.lastIndex).roundToInt()]) },
)

/** What manual exposure begins with: about what the camera chose last. */
private fun startingExposure(lens: LensCapabilities, readings: CameraReadings?): ManualExposure {
    val isos = ExposureSteps.iso(lens)
    val shutters = ExposureSteps.shutter(lens)
    return ManualExposure(
        iso = readings?.iso?.let { isos[nearest(isos, it)] } ?: DEFAULT_ISO.coerceIn(lens.isoMin, lens.isoMax),
        shutterNs = readings?.shutterNs?.let { shutters[nearest(shutters, it)] }
            ?: DEFAULT_SHUTTER_NS.coerceIn(lens.shutterMinNs, lens.shutterMaxNs),
    )
}

/** Compares in stops, as exposure does. */
private fun nearest(steps: List<Number>, value: Number): Int {
    val wanted = ln(value.toDouble().coerceAtLeast(1.0))
    return steps.indices.minBy { abs(ln(steps[it].toDouble().coerceAtLeast(1.0)) - wanted) }
}

private fun focusPosition(dioptres: Float, lens: LensCapabilities) =
    if (lens.closestFocusDioptres > 0) (1 - dioptres / lens.closestFocusDioptres).coerceIn(0f, 1f) else 1f

/** What the temperature dial shows. Without a temperature of its own, that is ordinary daylight. */
internal val WhiteBalance.kelvin get() = (this as? WhiteBalance.Temperature)?.kelvin ?: DAYLIGHT_KELVIN

private fun CaptureControls.withManual(change: ManualControls.() -> ManualControls) = copy(manual = manual.change())

/** A fraction of a second, or seconds once that is easier to read. */
internal fun shutterLabel(shutterNs: Long, locale: Locale): String {
    val seconds = shutterNs / 1_000_000_000.0
    if (seconds < 0.3) return "1/${(1 / seconds).roundToInt()}"
    val number = NumberFormat.getInstance(locale).apply { maximumFractionDigits = 1 }
    return "${number.format(seconds)} s"
}

private const val DEFAULT_ISO = 100
private const val DEFAULT_SHUTTER_NS = 16_666_667L
private const val DAYLIGHT_KELVIN = 5_500
private const val FOCUS_STEP = 0.02f
