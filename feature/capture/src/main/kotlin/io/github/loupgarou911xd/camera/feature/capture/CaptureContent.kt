// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.feature.capture

import android.text.format.DateUtils
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.getTextLayoutResult
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.loupgarou911xd.camera.core.camera.CaptureMode
import io.github.loupgarou911xd.camera.core.camera.EngineState
import io.github.loupgarou911xd.camera.core.camera.FailureReason
import io.github.loupgarou911xd.camera.core.camera.FlashMode
import io.github.loupgarou911xd.camera.core.camera.FocusPoint
import io.github.loupgarou911xd.camera.core.camera.LensCapabilities
import io.github.loupgarou911xd.camera.core.settings.PrivacyLevel
import io.github.loupgarou911xd.camera.core.ui.R as UiR
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.delay

/**
 * The whole capture screen without the camera, so that it can be tested with any state. [phoneDegrees] is how the
 * phone is held, clockwise, which the screen does not follow while its rotation is locked. Null means that it does.
 */
@Composable
internal fun CaptureContent(
    state: CaptureUiState,
    actions: CaptureActions,
    onOpenSettings: (() -> Unit)?,
    onOpenLastShot: (String) -> Unit,
    displayDegrees: Int = currentDisplayDegrees(),
    phoneDegrees: Int? = null,
    preview: @Composable (Modifier) -> Unit,
) {
    val keyFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) { keyFocus.requestFocus() }
    val scope = rememberCoroutineScope()
    val keys = remember(scope) { HardwareKeys(scope) }

    PanoramaFeel(state.panorama)

    val view = LocalView.current
    val staysOn = state.isOccupied
    DisposableEffect(staysOn) {
        view.keepScreenOn = staysOn
        onDispose { view.keepScreenOn = false }
    }

    BoxWithConstraints(
        Modifier
            .fillMaxSize()
            .background(Color.Black)
            .onPreviewKeyEvent { keys.onKey(it.nativeKeyEvent, state, actions) }
            .focusRequester(keyFocus)
            .focusable(),
    ) {
        val wide = maxWidth > maxHeight
        val halfTurn = wide && displayDegrees == 270
        Viewfinder(state, actions, displayDegrees, halfTurn, preview, Modifier.align(Alignment.Center))

        (state.engine as? EngineState.Failed)?.let {
            Failure(it.reason, actions::onRetry, Modifier.align(Alignment.Center))
        }
        exposureCountdown(state.exposingNs)?.let {
            Text(
                stringResource(R.string.exposing_seconds, it),
                color = Color.White,
                style = MaterialTheme.typography.displaySmall,
                modifier = Modifier.align(Alignment.Center).background(SCRIM, CircleShape).padding(horizontal = 16.dp),
            )
        }
        state.merge.progress?.let { MergeProgress(it, Modifier.align(Alignment.Center)) }
        state.countdown?.let {
            Text(
                it.toString(),
                color = Color.White,
                style = MaterialTheme.typography.displayLarge,
                modifier = Modifier.align(Alignment.Center).semantics { liveRegion = LiveRegionMode.Assertive },
            )
        }

        CompositionLocalProvider(LocalHalfTurn provides halfTurn) {
            TopRow(
                state,
                actions,
                onOpenSettings,
                Modifier.align(if (halfTurn) Alignment.BottomStart else Alignment.TopStart).safeDrawingPadding(),
            )
            val end = when {
                halfTurn -> AbsoluteAlignment.CenterLeft
                wide -> AbsoluteAlignment.CenterRight
                else -> Alignment.BottomCenter
            }
            val showsPanels = state.mode == CaptureMode.PRO || state.mode == CaptureMode.PANORAMA
            val panels = @Composable { modifier: Modifier ->
                if (state.mode == CaptureMode.PANORAMA) {
                    // It could cover the countdown.
                    PanoramaGuide(state.panorama, displayDegrees, phoneDegrees, modifier, isHidden = state.countdown != null)
                } else {
                    Panels(state, actions, modifier)
                }
            }
            // Below or, turned around, above the top row, which keeps its place on the phone.
            val besideTopRow = Modifier
                .align(if (halfTurn) AbsoluteAlignment.BottomRight else if (wide) AbsoluteAlignment.TopLeft else Alignment.TopCenter)
                .safeDrawingPadding()
                .padding(if (halfTurn) PaddingValues(bottom = 64.dp) else PaddingValues(top = 64.dp))
                .padding(horizontal = 16.dp)
            // All that the other controls and the system leave, since text must fit on a small screen.
            val free = if (wide) {
                val bars = WindowInsets.safeDrawing.asPaddingValues().let {
                    it.calculateLeftPadding(LayoutDirection.Ltr) + it.calculateRightPadding(LayoutDirection.Ltr)
                }
                (maxWidth - bars - 332.dp).coerceIn(200.dp, 480.dp)
            } else {
                480.dp
            }
            if (showsPanels && wide) {
                val isPanorama = state.mode == CaptureMode.PANORAMA
                // The histogram is in the corner beyond.
                val taken = if (isPanorama && state.aids.histogram != null && !state.panorama.isRunning) HISTOGRAM_HEIGHT + 16.dp else 0.dp
                Column(
                    modifier = besideTopRow
                        .padding(if (halfTurn) PaddingValues(top = taken) else PaddingValues(bottom = taken))
                        .width(if (isPanorama) free else (maxWidth - 348.dp).coerceIn(240.dp, 480.dp)),
                    verticalArrangement = turningColumn(Arrangement.spacedBy(8.dp)),
                ) { panels(Modifier) }
            }
            Column(
                modifier = Modifier
                    .align(end)
                    .safeDrawingPadding()
                    // The panels must not reach the top row.
                    .padding(top = if (showsPanels && !wide) 64.dp else 0.dp)
                    .padding(16.dp)
                    .then(if (wide) Modifier.width(300.dp) else Modifier.widthIn(max = 480.dp).fillMaxWidth()),
                verticalArrangement = turningColumn(Arrangement.spacedBy(12.dp)),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                // With a weight, the panels only get what the other controls leave over.
                if (showsPanels && !wide) panels(Modifier.weight(1f, fill = false))
                LensRow(state, actions)
                if (state.modes.size > 1) {
                    // The space stays while recording so that the other controls do not move.
                    Box(Modifier.height(48.dp).testTag("modes")) { if (!state.isOccupied) ModeRow(state, actions::onMode) }
                }
                ShutterRow(state, actions, onOpenLastShot)
            }
            // Over the panels if need be, but clear of the top row and the shutter, which it must not move either.
            Messages(state.message, actions, besideTopRow.padding(bottom = if (wide) 0.dp else 112.dp).widthIn(max = free))
        }
    }
}

@Composable
private fun Panels(state: CaptureUiState, actions: CaptureActions, modifier: Modifier = Modifier) {
    val closeOnDrag = rememberCloseOnDrag { actions.pro.onOpen(false) }
    Column(
        modifier = modifier.testTag("panels").nestedScroll(closeOnDrag)
            // Turned around, the first panel is at the bottom, and that is where scrolling starts.
            // The stretch at the end of scrolling never comes to rest here and would redraw the screen forever.
            .verticalScroll(rememberScrollState(), reverseScrolling = LocalHalfTurn.current, overscrollEffect = null),
        verticalArrangement = turningColumn(Arrangement.spacedBy(8.dp)),
    ) {
        SeriesPanel(state, actions.series)
        ProPanel(state, actions.pro)
    }
}

/** The seconds that a long exposure still takes, or null if there is none. */
@Composable
private fun exposureCountdown(exposingNs: Long?): Int? {
    var left by remember(exposingNs) { mutableStateOf(exposingNs?.let { ((it + 999_999_999) / 1_000_000_000).toInt() }) }
    LaunchedEffect(exposingNs) {
        while ((left ?: 0) > 0) {
            delay(1_000)
            left = left?.minus(1)
        }
    }
    return left
}

@Composable
private fun currentDisplayDegrees(): Int {
    // Reading the configuration makes this run again when the screen turns.
    LocalConfiguration.current
    return (LocalView.current.display?.rotation ?: 0) * 90
}

@Composable
private fun Viewfinder(
    state: CaptureUiState,
    actions: CaptureActions,
    displayDegrees: Int,
    halfTurn: Boolean,
    preview: @Composable (Modifier) -> Unit,
    modifier: Modifier = Modifier,
) {
    val size = state.previewSize ?: return
    val lens = state.lens ?: return
    val sideways = (lens.sensorOrientation - displayDegrees) % 180 != 0
    val ratio = if (sideways) size.height.toFloat() / size.width else size.width.toFloat() / size.height
    val current by rememberUpdatedState(state)
    val currentDegrees by rememberUpdatedState(displayDegrees)
    val towardsNext by rememberUpdatedState(if (halfTurn) -1 else 1)
    val swipe = remember { ModeSwipe() }
    var touched by remember { mutableStateOf<IntOffset?>(null) }
    LaunchedEffect(touched) {
        delay(FOCUS_RING_MS)
        touched = null
    }

    Box(
        modifier
            .aspectRatio(ratio)
            .testTag("preview")
            .pointerInput(actions) {
                detectTapGestures { position ->
                    val onScreen = FocusPoint(position.x / this.size.width, position.y / this.size.height)
                    touched = IntOffset(position.x.roundToInt(), position.y.roundToInt())
                    actions.onFocus(toNaturalPosition(onScreen, currentDegrees))
                }
            }
            .pointerInput(actions) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    swipe.start()
                }
            }
            .pointerInput(actions) {
                var dragged = 0f
                detectTransformGestures { _, pan, zoom, _ ->
                    if (!current.isRecording) {
                        val steps = swipe.move(pan, zoom, SWIPE.toPx()) * towardsNext
                        val next = current.modes.getOrNull(current.modes.indexOf(current.mode) + steps)
                        if (steps != 0 && next != null) actions.onMode(next)
                    }
                    val range = current.lens?.let { it.evMax - it.evMin } ?: 0
                    if (zoom != 1f) {
                        if (current.mode != CaptureMode.PANORAMA) actions.onZoom(current.controls.zoom * zoom)
                    } else if (range > 0 && abs(pan.y) > abs(pan.x)) {
                        // Dragging over the full height covers the full range.
                        val step = this.size.height.toFloat() / range
                        dragged -= pan.y
                        val steps = (dragged / step).toInt()
                        if (steps != 0) {
                            dragged -= steps * step
                            actions.onExposure(current.controls.evIndex + steps)
                        }
                    }
                }
            },
    ) {
        preview(Modifier.fillMaxSize())
        if (state.settings.grid) Grid(Modifier.fillMaxSize())
        AidsOverlay(state, displayDegrees, Modifier.fillMaxSize())
        // During a panorama, its guide has one, and could cover this one.
        if (state.settings.level && !state.panorama.isRunning) Level(displayDegrees, Modifier.fillMaxSize())
        touched?.let { centre ->
            Box(
                Modifier
                    .offset { centre - IntOffset(32.dp.roundToPx(), 32.dp.roundToPx()) }
                    .size(64.dp)
                    .border(2.dp, Color.White, CircleShape),
            )
        }
    }
}

/** Turns a sideways swipe with one finger into a step to the next mode, at most once per touch. */
private class ModeSwipe {
    private var distance = 0f
    private var done = false

    fun start() {
        distance = 0f
        done = false
    }

    fun move(pan: Offset, zoom: Float, threshold: Float): Int {
        if (zoom != 1f) done = true
        if (done || abs(pan.x) <= abs(pan.y)) return 0
        distance += pan.x
        if (abs(distance) < threshold) return 0
        done = true
        return if (distance < 0) 1 else -1
    }
}

@Composable
private fun ModeRow(state: CaptureUiState, onMode: (CaptureMode) -> Unit) {
    Row(
        // With large text or on a small screen, not every mode fits at once.
        modifier = Modifier.clip(CircleShape).background(SCRIM).horizontalScroll(rememberScrollState()),
        horizontalArrangement = turningRow(Arrangement.Start),
    ) {
        for (option in state.modes) {
            val active = option == state.mode
            val place = remember { BringIntoViewRequester() }
            if (active) LaunchedEffect(state.modes) { place.bringIntoView() }
            Box(
                modifier = Modifier
                    .bringIntoViewRequester(place)
                    .heightIn(min = 48.dp)
                    .widthIn(min = 72.dp)
                    .clip(CircleShape)
                    .background(if (active) Color.White else Color.Transparent)
                    .selectable(active, role = Role.Tab) { onMode(option) }
                    .padding(horizontal = 8.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(stringResource(modeName(option)), color = if (active) Color.Black else Color.White)
            }
        }
    }
}

@Composable
private fun RecordingClock(seconds: Int, paused: Boolean) {
    Row(
        modifier = Modifier.heightIn(min = 48.dp).background(SCRIM, CircleShape).padding(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(12.dp).background(if (paused) Color.Gray else RECORD_RED, CircleShape))
        Text(DateUtils.formatElapsedTime(seconds.toLong()), color = Color.White)
    }
}

@Composable
private fun TopRow(
    state: CaptureUiState,
    actions: CaptureActions,
    onOpenSettings: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    // The camera uses neither flash nor merging for a panorama, whatever was chosen for photos.
    val isPanorama = state.mode == CaptureMode.PANORAMA
    Row(
        modifier = modifier.fillMaxWidth().padding(8.dp),
        horizontalArrangement = turningRow(Arrangement.SpaceEvenly),
    ) {
        if (state.lens?.hasFlash == true && !isPanorama) {
            ChoiceMenu(
                icon = flashIcon(state.controls.flash),
                label = { stringResource(R.string.flash_label, it) },
                options = when {
                    !state.mode.takesPhotos -> STEADY_LIGHT
                    // There is nothing to measure for an exposure that is set by hand.
                    state.mode == CaptureMode.PRO && state.controls.manual.exposure != null ->
                        FlashMode.entries - FlashMode.AUTO

                    else -> FlashMode.entries
                },
                selected = state.controls.flash,
                name = { stringResource(flashName(it)) },
                onSelect = actions::onFlash,
            )
        }
        if (state.isRecording) {
            RecordingClock(state.recordedSeconds ?: 0, state.engine == EngineState.Recording(paused = true))
            return@Row
        }
        if (state.mode != CaptureMode.SCAN) {
            ChoiceMenu(
                icon = R.drawable.ic_timer,
                label = { stringResource(R.string.timer_label, it) },
                options = listOf(0, 3, 10),
                selected = state.settings.timerSeconds,
                name = { if (it == 0) stringResource(R.string.off) else pluralStringResource(R.plurals.timer_seconds, it, it) },
                onSelect = actions::onTimer,
                enabled = !state.panorama.isRunning,
            )
        }
        if (!isPanorama) MergeButton(state, actions.merge)
        if (state.mode.takesPhotos) AidsButton(state, actions.aids)
        PrivacyButton(state.settings.privacy, enabled = !state.panorama.isRunning, actions::onPrivacy)
        if (onOpenSettings != null) {
            PictureButton(UiR.drawable.ic_settings, stringResource(R.string.settings), onClick = onOpenSettings)
        }
    }
}

@Composable
private fun PictureButton(
    @DrawableRes icon: Int,
    label: String,
    enabled: Boolean = true,
    isLit: Boolean = false,
    note: String? = null,
    onClick: () -> Unit,
) {
    val tint = if (isLit) Color.Black else Color.White
    IconButton(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier
            .size(48.dp)
            .alpha(if (enabled) 1f else 0.4f)
            .background(if (isLit) Color.White else SCRIM, CircleShape),
    ) {
        if (note == null) {
            Icon(painterResource(icon), contentDescription = label, tint = tint)
        } else {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(painterResource(icon), contentDescription = label, Modifier.size(20.dp), tint)
                Note(note, tint)
            }
        }
    }
}

/**
 * As large as the user wants it, as far as the round button has room. Only the eye gets it, as the label of the
 * button says the same and a screen reader would say it twice.
 */
@Composable
private fun Note(text: String, color: Color) {
    val size = with(LocalDensity.current) { minOf(11.sp.toDp(), 14.dp).toSp() }
    var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
    Text(
        text,
        // For tests, which also check that it fits.
        Modifier.clearAndSetSemantics {
            testTag = "note"
            getTextLayoutResult { results -> layout?.let(results::add) == true }
        },
        maxLines = 1,
        softWrap = false,
        onTextLayout = { layout = it },
        // The usual style has lines too high and letters too far apart for this.
        style = TextStyle(color, size, FontWeight.Medium),
    )
}

@Composable
internal fun <T> ChoiceMenu(
    @DrawableRes icon: Int,
    /** Tells TalkBack what is chosen now. */
    label: @Composable (String) -> String,
    options: List<T>,
    selected: T,
    name: @Composable (T) -> String,
    onSelect: (T) -> Unit,
    enabled: Boolean = true,
    /** Shows that it has an effect right now. */
    isLit: Boolean = false,
    /** For names that are not ordinary words within the label. */
    keepsCase: Boolean = false,
    /** A few characters below the icon. The label must say them too. */
    note: String? = null,
) {
    var open by remember { mutableStateOf(false) }
    LaunchedEffect(enabled) { if (!enabled) open = false }
    val locale = LocalConfiguration.current.locales[0]
    Box {
        PictureButton(icon, label(name(selected).let { if (keepsCase) it else it.lowercase(locale) }), enabled, isLit, note) { open = true }
        DropdownMenu(expanded = open && enabled, onDismissRequest = { open = false }) {
            for (option in options) {
                DropdownMenuItem(
                    text = { Text(name(option)) },
                    onClick = {
                        open = false
                        onSelect(option)
                    },
                    trailingIcon = {
                        if (option == selected) {
                            Icon(painterResource(R.drawable.ic_check), stringResource(R.string.option_selected))
                        }
                    },
                )
            }
        }
    }
}

@Composable
private fun PrivacyButton(level: PrivacyLevel, enabled: Boolean, onSelect: (PrivacyLevel) -> Unit) {
    var open by rememberSaveable { mutableStateOf(false) }
    val isPrivate = level == PrivacyLevel.PRIVATE
    PictureButton(
        if (isPrivate) R.drawable.ic_lock else R.drawable.ic_lock_open,
        stringResource(if (isPrivate) R.string.privacy_is_private else R.string.privacy_is_standard),
        enabled,
    ) { open = true }
    // It must not come back by itself afterwards.
    LaunchedEffect(enabled) { if (!enabled) open = false }
    if (!open || !enabled) return
    AlertDialog(
        onDismissRequest = { open = false },
        title = { Text(stringResource(R.string.privacy_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                for (option in PrivacyLevel.entries) {
                    val private = option == PrivacyLevel.PRIVATE
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .selectable(option == level, role = Role.RadioButton) {
                                open = false
                                onSelect(option)
                            }
                            .padding(vertical = 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        RadioButton(selected = option == level, onClick = null)
                        Column {
                            Text(
                                stringResource(if (private) R.string.privacy_private else R.string.privacy_standard),
                                style = MaterialTheme.typography.titleMedium,
                            )
                            Text(
                                stringResource(
                                    if (private) R.string.privacy_private_summary else R.string.privacy_standard_summary,
                                ),
                            )
                        }
                    }
                }
                Text(stringResource(R.string.privacy_limits), style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = { TextButton(onClick = { open = false }) { Text(stringResource(R.string.close)) } },
    )
}

@Composable
private fun LensRow(state: CaptureUiState, actions: CaptureActions) {
    val lens = state.lens ?: return
    var adjusting by rememberSaveable { mutableStateOf(false) }
    val isPanorama = state.mode == CaptureMode.PANORAMA
    // Nothing can be adjusted during a turn, and the hints need the room.
    if (adjusting && !state.panorama.isRunning) Sliders(state, lens, actions)
    Row(horizontalArrangement = turningRow(Arrangement.spacedBy(8.dp)), verticalAlignment = Alignment.CenterVertically) {
        // Another lens would end the clip.
        for (choice in state.choices.filter { !isPanorama && (!state.isOccupied || it.lens == lens) }) {
            val label = stringResource(R.string.zoom_to, choice.label)
            val active = choice.lens == lens && abs(choice.zoom - state.controls.zoom) < 0.05f
            Box(
                modifier = Modifier
                    .size(48.dp)
                    .background(if (active) Color.White else SCRIM, CircleShape)
                    .clip(CircleShape)
                    .selectable(active, role = Role.RadioButton) { actions.onLens(choice) }
                    .semantics { contentDescription = label },
                contentAlignment = Alignment.Center,
            ) {
                Text(choice.label, color = if (active) Color.Black else Color.White)
            }
        }
        // Without zoom, there may be nothing left to adjust.
        if (!isPanorama || lens.evMax > lens.evMin) {
            PictureButton(
                R.drawable.ic_adjust,
                stringResource(if (isPanorama) R.string.adjust_brightness else R.string.adjust),
                enabled = !state.panorama.isRunning,
            ) { adjusting = !adjusting }
        }
    }
}

@Composable
private fun Sliders(state: CaptureUiState, lens: LensCapabilities, actions: CaptureActions) {
    val hasZoom = lens.zoomMax > lens.zoomMin && state.mode != CaptureMode.PANORAMA
    val isManual = state.mode == CaptureMode.PRO && state.controls.manual.exposure != null
    val hasBrightness = lens.evMax > lens.evMin && !isManual
    if (!hasZoom && !hasBrightness) return
    val zoom = stringResource(R.string.zoom_value, state.controls.zoom)
    val brightness = stringResource(R.string.brightness_value, state.controls.evIndex * lens.evStep)
    Column(Modifier.background(SCRIM, MaterialTheme.shapes.large).padding(horizontal = 16.dp, vertical = 8.dp)) {
        if (hasZoom) {
            Text(zoom, color = Color.White)
            Slider(
                value = state.controls.zoom,
                onValueChange = actions::onZoom,
                valueRange = lens.zoomMin..lens.zoomMax,
                modifier = Modifier.semantics { contentDescription = zoom },
            )
        }
        if (hasBrightness) {
            Text(brightness, color = Color.White)
            Slider(
                value = state.controls.evIndex.toFloat(),
                onValueChange = { actions.onExposure(it.roundToInt()) },
                valueRange = lens.evMin.toFloat()..lens.evMax.toFloat(),
                modifier = Modifier.semantics { contentDescription = brightness },
            )
        }
    }
}

@Composable
private fun ShutterRow(state: CaptureUiState, actions: CaptureActions, onOpenLastShot: (String) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = turningRow(Arrangement.SpaceEvenly),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(56.dp)) {
            // Opening it would leave the app and end the clip.
            if (!state.isRecording) state.lastShot?.let { LastShot(it, onOpenLastShot) }
        }

        if (state.mode == CaptureMode.SCAN) {
            Text(
                stringResource(R.string.scan_hint),
                color = Color.White,
                textAlign = TextAlign.Center,
                modifier = Modifier.weight(1f).background(SCRIM, CircleShape).padding(16.dp),
            )
        } else {
            Shutter(state, actions)
        }

        Box(Modifier.size(56.dp), contentAlignment = Alignment.Center) {
            if (state.isRecording) {
                val paused = state.engine == EngineState.Recording(paused = true)
                PictureButton(
                    if (paused) R.drawable.ic_play else R.drawable.ic_pause,
                    stringResource(if (paused) R.string.resume_recording else R.string.pause_recording),
                    onClick = actions::onPause,
                )
            } else if (state.canFlip && !state.isOccupied) {
                PictureButton(R.drawable.ic_flip, stringResource(R.string.flip_camera), onClick = actions::onFlipCamera)
            }
        }
    }
}

@Composable
private fun Shutter(state: CaptureUiState, actions: CaptureActions) {
    val counting = state.countdown != null
    val label = stringResource(
        when {
            counting -> R.string.stop_timer
            state.series.isRunning || state.merge.isRunning -> R.string.stop_series
            state.panorama.isRunning -> R.string.panorama_stop
            state.isRecording -> R.string.stop_recording
            state.mode == CaptureMode.VIDEO -> R.string.record_video
            state.mode == CaptureMode.PANORAMA -> R.string.panorama_start
            else -> R.string.take_photo
        },
    )
    val showsStop = state.isRecording || state.series.isRunning || state.merge.isRunning || state.panorama.isRunning
    val shape = if (showsStop) MaterialTheme.shapes.small else CircleShape
    val fill = if (state.mode == CaptureMode.VIDEO) RECORD_RED else Color.White
    val enabled = state.shutterEnabled || counting
    Box(
        Modifier
            .size(80.dp)
            .alpha(if (enabled) 1f else 0.4f)
            .border(4.dp, Color.White, CircleShape)
            .clip(CircleShape)
            .clickable(enabled = enabled, role = Role.Button, onClick = actions::onShutter)
            .semantics { contentDescription = label }
            .padding(if (showsStop) 24.dp else 8.dp)
            .background(fill, shape),
    )
}

@Composable
private fun LastShot(uri: String, onOpen: (String) -> Unit) {
    val label = stringResource(R.string.last_shot)
    val picture = rememberThumbnail(uri, THUMBNAIL_PX)
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(SCRIM, CircleShape)
            .border(2.dp, Color.White, CircleShape)
            .clip(CircleShape)
            .clickable(role = Role.Button) { onOpen(uri) }
            .semantics { contentDescription = label },
    ) {
        picture?.let { Image(it.asImageBitmap(), contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) }
    }
}

@Composable
private fun Messages(message: CaptureMessage?, actions: CaptureActions, modifier: Modifier = Modifier) {
    if (message == CaptureMessage.CannotRemoveDetails) {
        AlertDialog(
            // "Don't save" deletes the file, so a tap beside the question must not count as an answer.
            onDismissRequest = {},
            title = { Text(stringResource(R.string.strip_failed_title)) },
            text = { Text(stringResource(R.string.strip_failed_text)) },
            confirmButton = {
                TextButton(onClick = actions::onSaveAsIs) { Text(stringResource(R.string.save_anyway)) }
            },
            dismissButton = {
                TextButton(onClick = actions::onDoNotSave) { Text(stringResource(R.string.do_not_save)) }
            },
        )
        return
    }
    val host = remember { SnackbarHostState() }
    val text = when (message) {
        null -> null
        is CaptureMessage.Note -> stringResource(message.text, *message.args.toTypedArray())
        else -> stringResource(textFor(message))
    }
    LaunchedEffect(text) {
        if (text == null) return@LaunchedEffect
        host.showSnackbar(text)
        actions.onMessageShown()
    }
    SnackbarHost(host, modifier) { data ->
        // The largest text may need more room than there is.
        Snackbar { Text(data.visuals.message, Modifier.verticalScroll(rememberScrollState())) }
    }
}

@Composable
private fun Failure(reason: FailureReason, onRetry: () -> Unit, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier.padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(stringResource(messageFor(reason)), color = Color.White, textAlign = TextAlign.Center)
        Button(onClick = onRetry) { Text(stringResource(R.string.retry)) }
    }
}

@StringRes
private fun textFor(message: CaptureMessage) = when (message) {
    CaptureMessage.CannotRemoveDetails -> R.string.strip_failed_text
    CaptureMessage.StorageFull -> R.string.storage_full
    CaptureMessage.SaveFailed -> R.string.save_failed
    CaptureMessage.CaptureFailed -> R.string.capture_failed
    CaptureMessage.PhotoGivenUp -> R.string.photo_given_up
    CaptureMessage.PhotoMissing -> R.string.photo_missing
    CaptureMessage.RawMissing -> R.string.raw_missing
    CaptureMessage.NotStraightened -> R.string.not_straightened
    CaptureMessage.SavedSmaller -> R.string.saved_smaller
    is CaptureMessage.Note -> message.text
    CaptureMessage.UsedDefaultFolder -> R.string.used_default_folder
    CaptureMessage.RecordingWithoutSound -> R.string.recording_without_sound
    CaptureMessage.RecordingInterrupted -> R.string.recording_interrupted
    CaptureMessage.RecordingRanOutOfSpace -> R.string.recording_out_of_space
    CaptureMessage.RecordingFailed -> R.string.recording_failed
    CaptureMessage.NothingRecorded -> R.string.nothing_recorded
}

@StringRes
private fun messageFor(reason: FailureReason) = when (reason) {
    FailureReason.IN_USE -> R.string.failure_in_use
    FailureReason.DISCONNECTED -> R.string.failure_disconnected
    FailureReason.DISABLED -> R.string.failure_disabled
    FailureReason.SESSION_REFUSED -> R.string.failure_session_refused
    FailureReason.DEVICE_ERROR -> R.string.failure_device_error
    FailureReason.NO_PERMISSION -> R.string.failure_no_permission
}

/** From left to right. */
private val CaptureUiState.modes
    get() = CaptureMode.entries.filter {
        if (!canChangeMode) return@filter it == mode
        when (it) {
            CaptureMode.SCAN -> canScan
            CaptureMode.PHOTO -> true
            CaptureMode.PRO -> canUsePro
            CaptureMode.PANORAMA -> panorama.isOffered
            CaptureMode.VIDEO -> canRecord
        }
    }

@StringRes
private fun modeName(mode: CaptureMode) = when (mode) {
    CaptureMode.SCAN -> R.string.mode_scan
    CaptureMode.PHOTO -> R.string.mode_photo
    CaptureMode.PRO -> R.string.mode_pro
    CaptureMode.PANORAMA -> R.string.mode_panorama
    CaptureMode.VIDEO -> R.string.mode_video
}

@StringRes
private fun flashName(mode: FlashMode) = when (mode) {
    FlashMode.OFF -> R.string.off
    FlashMode.AUTO -> R.string.flash_auto
    FlashMode.ON -> R.string.flash_on
    FlashMode.TORCH -> R.string.flash_torch
}

@DrawableRes
private fun flashIcon(mode: FlashMode) = when (mode) {
    FlashMode.OFF -> R.drawable.ic_flash_off
    FlashMode.AUTO -> R.drawable.ic_flash_auto
    FlashMode.ON -> R.drawable.ic_flash_on
    FlashMode.TORCH -> R.drawable.ic_torch
}

private val SCRIM = Color.Black.copy(alpha = 0.5f)
private val RECORD_RED = Color(0xFFE53935)
private val STEADY_LIGHT = listOf(FlashMode.OFF, FlashMode.TORCH)
private val SWIPE = 64.dp
private const val FOCUS_RING_MS = 1_500L
private const val THUMBNAIL_PX = 192
