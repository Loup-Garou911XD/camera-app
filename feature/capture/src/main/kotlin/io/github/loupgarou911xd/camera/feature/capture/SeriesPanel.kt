// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.feature.capture

import android.text.format.DateUtils
import android.text.format.Formatter
import android.view.Window
import android.view.WindowManager
import androidx.activity.compose.LocalActivity
import androidx.annotation.StringRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import io.github.loupgarou911xd.camera.core.camera.CaptureMode
import io.github.loupgarou911xd.camera.core.camera.LensCapabilities
import io.github.loupgarou911xd.camera.core.settings.AppSettings
import io.github.loupgarou911xd.camera.core.settings.ExposureStep
import io.github.loupgarou911xd.camera.core.settings.RawChoice
import io.github.loupgarou911xd.camera.core.settings.SeriesKind
import java.text.NumberFormat
import kotlin.math.roundToInt
import kotlinx.coroutines.delay

/** Setup and progress of a series. Shown only in Pro mode. */
@Composable
internal fun SeriesPanel(state: CaptureUiState, actions: SeriesActions, modifier: Modifier = Modifier) {
    val lens = state.lens ?: return
    if (state.series.isRunning) return SeriesStatus(state.series, actions, modifier)
    var open by rememberSaveable { mutableStateOf(false) }
    FlowRow(
        modifier = modifier,
        horizontalArrangement = turningRow(Arrangement.spacedBy(8.dp)),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        PanelButton(summary(state, lens)) { open = true }
        if (state.settings.seriesOn(lens) == SeriesKind.FOCUS) {
            val near = state.series.near ?: lens.closestFocusDioptres
            val far = state.series.far ?: 0f
            PanelButton(stringResource(R.string.series_set_near, closeness(near, lens)), actions::onNear)
            PanelButton(stringResource(R.string.series_set_far, closeness(far, lens)), actions::onFar)
        }
    }
    if (open) SeriesSetup(state, lens, actions) { open = false }
}

/** What a running series needs from the screen, such as dimming it, and what an earlier one left behind. */
@Composable
internal fun SeriesEffects(state: CaptureUiState, actions: SeriesActions) {
    if (state.mode == CaptureMode.PRO && state.settings.series == SeriesKind.STAR_TRAILS) {
        DeviceRotationEffect(actions::onRotation)
    }
    if (state.series.trail != null) DimmedScreen()
    // Another app that asked for a photo must not get to see it either.
    if (state.series.hasLeftover && !state.isLocked && state.canChangeMode) {
        AlertDialog(
            // Discarding deletes the picture, so a tap beside the question must not count as an answer.
            onDismissRequest = {},
            title = { Text(stringResource(R.string.trails_leftover_title)) },
            text = { Text(stringResource(R.string.trails_leftover_text), Modifier.verticalScroll(rememberScrollState())) },
            confirmButton = {
                TextButton(onClick = { actions.onLeftover(save = true) }) { Text(stringResource(R.string.trails_leftover_save)) }
            },
            dismissButton = {
                TextButton(onClick = { actions.onLeftover(save = false) }) {
                    Text(stringResource(R.string.trails_leftover_discard))
                }
            },
        )
    }
}

/** Saves the battery and keeps light away from the lens. A touch only brightens the screen again. */
@Composable
private fun DimmedScreen() {
    val window = LocalActivity.current?.window ?: return
    var touches by remember { mutableIntStateOf(0) }
    var isDim by remember { mutableStateOf(false) }
    LaunchedEffect(touches) {
        delay(BRIGHT_MS)
        isDim = true
    }
    if (!isDim) return
    DisposableEffect(window) {
        window.setBrightness(DIM)
        onDispose { window.setBrightness(WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE) }
    }
    val label = stringResource(R.string.trails_brighten)
    Popup {
        Box(
            Modifier
                .fillMaxSize()
                .clickable(interactionSource = null, indication = null) {
                    isDim = false
                    touches++
                }
                .semantics { contentDescription = label },
        )
    }
}

private fun Window.setBrightness(value: Float) {
    attributes = attributes.apply { screenBrightness = value }
}

@Composable
private fun SeriesStatus(series: SeriesState, actions: SeriesActions, modifier: Modifier) {
    if (series.question.isNotEmpty()) TrailQuestion(series.question, actions::onAnswer)
    if (series.trail != null) return TrailStatus(series.trail, series.isStopping, modifier)
    val progress = series.progress ?: return
    Text(
        if (series.isStopping) {
            stringResource(R.string.series_stopping)
        } else {
            stringResource(R.string.series_progress, progress.done + 1, progress.total)
        },
        color = Color.White,
        modifier = modifier
            .background(PANEL, PANEL_SHAPE)
            .padding(horizontal = 16.dp, vertical = 12.dp)
            .semantics { liveRegion = LiveRegionMode.Polite },
    )
}

@Composable
private fun TrailStatus(trail: TrailProgress, isStopping: Boolean, modifier: Modifier) {
    Row(
        modifier = modifier.background(PANEL, PANEL_SHAPE).padding(12.dp),
        horizontalArrangement = turningRow(Arrangement.spacedBy(12.dp)),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        trail.picture?.let {
            Image(
                it.asImageBitmap(),
                stringResource(R.string.trails_picture),
                Modifier.weight(1f, fill = false).heightIn(max = 160.dp).clip(MaterialTheme.shapes.small),
            )
        }
        Column {
            if (isStopping) {
                Text(stringResource(R.string.trails_saving), color = Color.White)
            } else {
                val passed = DateUtils.formatElapsedTime(trail.seconds.toLong())
                val total = trail.totalSeconds?.let { DateUtils.formatElapsedTime(it.toLong()) }
                Text(if (total == null) passed else stringResource(R.string.trails_time, passed, total), color = Color.White)
                Text(stringResource(R.string.trails_shots, trail.shots), color = Color.White)
            }
        }
    }
}

@Composable
private fun TrailQuestion(warnings: List<TrailWarning>, onAnswer: (Boolean) -> Unit) {
    AlertDialog(
        onDismissRequest = { onAnswer(false) },
        title = { Text(stringResource(R.string.trails_question)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                for (warning in warnings) {
                    val text = when (warning) {
                        TrailWarning.HEAT -> R.string.trails_already_hot
                        TrailWarning.BATTERY -> R.string.trails_low_battery
                        TrailWarning.SPACE -> R.string.trails_low_space
                    }
                    Text(stringResource(text))
                }
            }
        },
        confirmButton = { TextButton(onClick = { onAnswer(true) }) { Text(stringResource(R.string.trails_start_anyway)) } },
        dismissButton = { TextButton(onClick = { onAnswer(false) }) { Text(stringResource(R.string.trails_cancel)) } },
    )
}

@Composable
private fun PanelButton(text: String, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .heightIn(min = 48.dp)
            .clip(PANEL_SHAPE)
            .background(PANEL)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) { Text(text, color = Color.White) }
}

@Composable
private fun summary(state: CaptureUiState, lens: LensCapabilities): String = when (state.settings.seriesOn(lens)) {
    SeriesKind.EXPOSURE -> plannedPhotos(state, lens).let { pluralStringResource(R.plurals.series_exposure_now, it, it) }
    SeriesKind.FOCUS -> plannedPhotos(state, lens).let { pluralStringResource(R.plurals.series_focus_now, it, it) }
    SeriesKind.STAR_TRAILS -> stringResource(R.string.trails_now, duration(state.settings.trailMinutes))
    SeriesKind.OFF -> stringResource(R.string.series_off)
}

/** Can be fewer than chosen, because of the lens's limits. */
private fun plannedPhotos(state: CaptureUiState, lens: LensCapabilities): Int {
    val fixed = SeriesPlanner.fixed(state.controls.manual, state.readings, lens) ?: return wantedPhotos(state.settings, lens)
    return SeriesPlanner.photos(state.settings, fixed, lens, state.series).size
}

private fun wantedPhotos(settings: AppSettings, lens: LensCapabilities) =
    if (settings.seriesOn(lens) == SeriesKind.FOCUS) settings.focusShots else settings.exposureShots

/** Phones rarely know real distances, so focus is shown as a share of the closest it can get. */
private fun closeness(dioptres: Float, lens: LensCapabilities) =
    (dioptres / lens.closestFocusDioptres * 100).roundToInt().coerceIn(0, 100)

@Composable
private fun SeriesSetup(state: CaptureUiState, lens: LensCapabilities, actions: SeriesActions, onClose: () -> Unit) {
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(stringResource(R.string.series_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                val chosen = state.settings.seriesOn(lens)
                for (kind in seriesKinds(lens)) {
                    KindRow(kind, kind == chosen) { actions.onSetup { it.copy(series = kind) } }
                    if (kind == chosen) KindOptions(state, lens, actions)
                }
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text(stringResource(R.string.close)) } },
    )
}

@Composable
private fun KindRow(kind: SeriesKind, chosen: Boolean, onChoose: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .selectable(chosen, role = Role.RadioButton, onClick = onChoose)
            .padding(vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        RadioButton(selected = chosen, onClick = null)
        Column {
            Text(stringResource(kindName(kind)), style = MaterialTheme.typography.titleMedium)
            kindSummary(kind)?.let { Text(stringResource(it)) }
        }
    }
}

@Composable
private fun KindOptions(state: CaptureUiState, lens: LensCapabilities, actions: SeriesActions) {
    val settings = state.settings
    when (settings.seriesOn(lens)) {
        SeriesKind.EXPOSURE -> {
            Chips(AppSettings.EXPOSURE_SHOTS, settings.exposureShots, { photos(it) }) { count ->
                actions.onSetup { it.copy(exposureShots = count) }
            }
            Text(stringResource(R.string.series_step))
            Chips(ExposureStep.entries, settings.exposureStep, { stringResource(stepName(it)) }) { step ->
                actions.onSetup { it.copy(exposureStep = step) }
            }
            val planned = plannedPhotos(state, lens)
            if (planned < settings.exposureShots) {
                Text(stringResource(R.string.series_fewer, planned, settings.exposureShots))
            }
        }

        SeriesKind.FOCUS -> {
            Chips(AppSettings.FOCUS_SHOTS.toList(), settings.focusShots, { photos(it) }) { count ->
                actions.onSetup { it.copy(focusShots = count) }
            }
            Text(stringResource(R.string.series_points_hint))
        }

        SeriesKind.STAR_TRAILS -> TrailOptions(state, lens, actions)
        SeriesKind.OFF -> Unit
    }
}

@Composable
private fun TrailOptions(state: CaptureUiState, lens: LensCapabilities, actions: SeriesActions) {
    val settings = state.settings
    val manual = state.controls.manual
    val shutterNs = (manual.exposure ?: trailStart(manual, lens).exposure!!).shutterNs
    Chips(AppSettings.TRAIL_MINUTES, settings.trailMinutes, { duration(it) }) { minutes ->
        actions.onSetup { it.copy(trailMinutes = minutes) }
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        val seconds = NumberFormat.getNumberInstance(LocalConfiguration.current.locales[0]).format(shutterNs / 1e9)
        Text(stringResource(R.string.trails_length, seconds))
        Text(stringResource(R.string.trails_advice))
        if (settings.raw == RawChoice.ONLY && lens.raw) Text(stringResource(R.string.trails_need_photo))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .toggleable(settings.keepTrailShots, role = Role.Switch) { on ->
                    actions.onSetup { it.copy(keepTrailShots = on) }
                },
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(stringResource(R.string.trails_keep_shots), Modifier.weight(1f))
            Switch(settings.keepTrailShots, onCheckedChange = null)
        }
        if (settings.keepTrailShots) {
            val needs = trailNeeds(settings, lens, shutterNs)
            val space = Formatter.formatShortFileSize(LocalContext.current, needs.bytes)
            val text = if (settings.trailMinutes == 0) R.plurals.trails_space_hourly else R.plurals.trails_space_needed
            Text(pluralStringResource(text, needs.shots, needs.shots, space))
        }
    }
}

@Composable
private fun duration(minutes: Int) = when (minutes) {
    0 -> stringResource(R.string.trails_until_stopped)
    60 -> stringResource(R.string.trails_hour)
    else -> pluralStringResource(R.plurals.trails_minutes, minutes, minutes)
}

@Composable
private fun photos(count: Int) = pluralStringResource(R.plurals.series_photos, count, count)

@Composable
private fun <T> Chips(options: List<T>, selected: T, name: @Composable (T) -> String, onSelect: (T) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (option in options) {
            FilterChip(option == selected, onClick = { onSelect(option) }, label = { Text(name(option)) })
        }
    }
}

@StringRes
private fun kindName(kind: SeriesKind) = when (kind) {
    SeriesKind.OFF -> R.string.off
    SeriesKind.STAR_TRAILS -> R.string.trails
    SeriesKind.EXPOSURE -> R.string.series_exposure
    SeriesKind.FOCUS -> R.string.series_focus
}

@StringRes
private fun kindSummary(kind: SeriesKind) = when (kind) {
    SeriesKind.OFF -> null
    SeriesKind.STAR_TRAILS -> R.string.trails_summary
    SeriesKind.EXPOSURE -> R.string.series_exposure_summary
    SeriesKind.FOCUS -> R.string.series_focus_summary
}

@StringRes
private fun stepName(step: ExposureStep) = when (step) {
    ExposureStep.THIRD -> R.string.series_step_third
    ExposureStep.HALF -> R.string.series_step_half
    ExposureStep.ONE -> R.string.series_step_one
    ExposureStep.TWO -> R.string.series_step_two
}

private val PANEL = Color.Black.copy(alpha = 0.5f)
private val PANEL_SHAPE = RoundedCornerShape(24.dp)

private const val BRIGHT_MS = 10_000L

/** 0 would turn some screens off completely. */
private const val DIM = 0.01f
