// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.feature.capture

import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.loupgarou911xd.camera.core.camera.LensCapabilities
import io.github.loupgarou911xd.camera.core.settings.AppSettings
import io.github.loupgarou911xd.camera.core.settings.ExposureStep
import io.github.loupgarou911xd.camera.core.settings.SeriesKind
import kotlin.math.roundToInt

/** Setup and progress of a series. Shown only in Pro mode. */
@Composable
internal fun SeriesPanel(state: CaptureUiState, actions: SeriesActions, modifier: Modifier = Modifier) {
    val lens = state.lens ?: return
    if (state.series.isRunning) return SeriesStatus(state.series, modifier)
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

/** What the camera screen needs from a running series, such as dimming it. */
@Suppress("UNUSED_PARAMETER")
@Composable
internal fun SeriesEffects(state: CaptureUiState, actions: SeriesActions) = Unit

@Composable
private fun SeriesStatus(series: SeriesState, modifier: Modifier) {
    val progress = series.progress
    val text = when {
        series.isStopping -> stringResource(R.string.series_stopping)
        progress != null -> stringResource(R.string.series_progress, progress.done + 1, progress.total)
        else -> return
    }
    Text(
        text,
        color = Color.White,
        modifier = modifier
            .background(PANEL, PANEL_SHAPE)
            .padding(horizontal = 16.dp, vertical = 12.dp)
            .semantics { liveRegion = LiveRegionMode.Polite },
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
    SeriesKind.OFF, SeriesKind.STAR_TRAILS -> stringResource(R.string.series_off)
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

        SeriesKind.OFF, SeriesKind.STAR_TRAILS -> Unit
    }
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
    SeriesKind.OFF, SeriesKind.STAR_TRAILS -> R.string.off
    SeriesKind.EXPOSURE -> R.string.series_exposure
    SeriesKind.FOCUS -> R.string.series_focus
}

@StringRes
private fun kindSummary(kind: SeriesKind) = when (kind) {
    SeriesKind.OFF, SeriesKind.STAR_TRAILS -> null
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
