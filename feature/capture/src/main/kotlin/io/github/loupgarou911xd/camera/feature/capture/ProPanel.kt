// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.feature.capture

import android.hardware.camera2.CameraMetadata
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import io.github.loupgarou911xd.camera.core.camera.LensCapabilities
import io.github.loupgarou911xd.camera.core.camera.WhiteBalance
import kotlin.math.roundToInt

/** The Pro dial. Shown only in Pro mode. */
@Composable
internal fun ProPanel(state: CaptureUiState, actions: ProActions, modifier: Modifier = Modifier) {
    // The values must not change in the middle of a series.
    if (state.series.isRunning) return
    val lens = state.lens ?: return
    if (!state.pro.open) return OpenButton(state, actions, modifier)
    BoxWithConstraints(modifier) {
        Column(
            modifier = Modifier
                .testTag("pro panel")
                .fillMaxWidth()
                .heightIn(max = panelHeight(maxHeight))
                .clip(MaterialTheme.shapes.large)
                .background(SCRIM)
                .nestedScroll(rememberCloseOnDrag { actions.onOpen(false) })
                .verticalScroll(rememberScrollState())
                .padding(8.dp),
            verticalArrangement = turningColumn(Arrangement.Top),
        ) {
            Header(state.pro, actions)
            if (state.pro.tab == ProTab.WHITE_BALANCE) {
                BalanceRow(state.controls.manual.whiteBalance, lens, actions)
            } else {
                ValueRow(valueText(state), isAutomatic(state), actions)
            }
            DialRow(state, lens, actions)
        }
    }
}

/** The controls below must keep their size, so in portrait the panel scrolls rather than push them away. */
@Composable
private fun panelHeight(available: Dp): Dp {
    val window = LocalWindowInfo.current.containerSize
    val reserved = if (window.width > window.height) 0.dp else RESERVED
    return (available - reserved).coerceAtLeast(SMALLEST).coerceAtMost(available)
}

@Composable
private fun OpenButton(state: CaptureUiState, actions: ProActions, modifier: Modifier) {
    val values = state.controls.manual.exposure?.let {
        stringResource(R.string.pro_exposure, it.iso, shutterText(it.shutterNs))
    }
    val name = stringResource(R.string.pro_open)
    val label = if (values == null) name else stringResource(R.string.pro_open_values, values)
    Row(
        modifier = modifier
            .heightIn(min = 48.dp)
            .clip(CircleShape)
            .background(SCRIM)
            .clickable(role = Role.Button) { actions.onOpen(true) }
            .semantics { contentDescription = label }
            .padding(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(painterResource(R.drawable.ic_pro_open), contentDescription = null, tint = Color.White)
        Text(values ?: name, color = Color.White)
    }
}

/** Runs [onClose] once a downward drag has gone past the top of the panel far enough. */
@Composable
private fun rememberCloseOnDrag(onClose: () -> Unit): NestedScrollConnection {
    val close by rememberUpdatedState(onClose)
    val distance = with(LocalDensity.current) { 48.dp.toPx() }
    return remember(distance) {
        object : NestedScrollConnection {
            private var dragged = 0f

            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                if (source != NestedScrollSource.UserInput) return Offset.Zero
                val before = dragged
                dragged = (dragged + available.y).coerceAtLeast(0f)
                if (before < distance && dragged >= distance) close()
                return Offset.Zero
            }

            override suspend fun onPreFling(available: Velocity): Velocity {
                dragged = 0f
                return Velocity.Zero
            }
        }
    }
}

@Composable
private fun Header(pro: ProState, actions: ProActions) {
    Row(horizontalArrangement = turningRow(Arrangement.Start), verticalAlignment = Alignment.CenterVertically) {
        Row(
            modifier = Modifier.weight(1f).horizontalScroll(rememberScrollState()),
            horizontalArrangement = turningRow(Arrangement.Start),
        ) {
            for (tab in pro.tabs) {
                Choice(stringResource(tabName(tab)), tab == pro.tab, Role.Tab) { actions.onTab(tab) }
            }
        }
        RoundButton(R.drawable.ic_pro_close, stringResource(R.string.pro_close)) { actions.onOpen(false) }
    }
}

@Composable
private fun ValueRow(value: String, isAutomatic: Boolean, actions: ProActions) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(value, color = Color.White, modifier = Modifier.weight(1f).padding(horizontal = 12.dp))
        Choice(stringResource(R.string.pro_auto), isAutomatic) { actions.onAuto() }
    }
}

@Composable
private fun BalanceRow(balance: WhiteBalance, lens: LensCapabilities, actions: ProActions) {
    Row(Modifier.horizontalScroll(rememberScrollState())) {
        Choice(stringResource(R.string.pro_auto), balance == WhiteBalance.Auto) { actions.onAuto() }
        Choice(stringResource(R.string.pro_balance_lock), balance == WhiteBalance.Locked) {
            actions.onWhiteBalance(WhiteBalance.Locked)
        }
        for (mode in lens.awbModes) {
            val name = balanceName(mode) ?: continue
            val preset = WhiteBalance.Preset(mode)
            Choice(stringResource(name), balance == preset) { actions.onWhiteBalance(preset) }
        }
        if (lens.canSetTemperature) {
            Choice(stringResource(R.string.pro_kelvin, balance.kelvin), balance is WhiteBalance.Temperature) {
                actions.onWhiteBalance(WhiteBalance.Temperature(balance.kelvin))
            }
        }
    }
}

@Composable
private fun DialRow(state: CaptureUiState, lens: LensCapabilities, actions: ProActions) {
    val dial = dialFor(state.pro.tab, lens, state.controls, state.readings) ?: return
    val value = valueText(state)
    Row(Modifier.testTag("dial"), verticalAlignment = Alignment.CenterVertically) {
        RoundButton(R.drawable.ic_pro_less, stringResource(R.string.pro_less, value)) { actions.onStep(-1) }
        Slider(
            value = dial.position,
            onValueChange = actions::onSlide,
            modifier = Modifier.weight(1f).padding(horizontal = 8.dp).semantics { contentDescription = value },
        )
        RoundButton(R.drawable.ic_pro_more, stringResource(R.string.pro_more, value)) { actions.onStep(1) }
    }
}

@Composable
private fun RoundButton(@DrawableRes icon: Int, label: String, onClick: () -> Unit) {
    IconButton(onClick = onClick, modifier = Modifier.size(48.dp)) {
        Icon(painterResource(icon), contentDescription = label, tint = Color.White)
    }
}

/** One of several options, of which one is in use. Scrolls into view when it is chosen. */
@Composable
private fun Choice(name: String, selected: Boolean, role: Role = Role.RadioButton, onSelect: () -> Unit) {
    val place = remember { BringIntoViewRequester() }
    if (selected) LaunchedEffect(Unit) { place.bringIntoView() }
    Box(
        modifier = Modifier
            .bringIntoViewRequester(place)
            .heightIn(min = 48.dp)
            .widthIn(min = 48.dp)
            .clip(CircleShape)
            .background(if (selected) Color.White else Color.Transparent)
            .selectable(selected, role = role, onClick = onSelect)
            .padding(horizontal = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(name, color = if (selected) Color.Black else Color.White, maxLines = 1)
    }
}

private fun isAutomatic(state: CaptureUiState): Boolean {
    val manual = state.controls.manual
    return when (state.pro.tab) {
        ProTab.BRIGHTNESS -> state.controls.evIndex == 0
        ProTab.ISO, ProTab.SHUTTER -> manual.exposure == null
        ProTab.FOCUS -> manual.focusDioptres == null
        ProTab.WHITE_BALANCE -> manual.whiteBalance == WhiteBalance.Auto
    }
}

/** What the dial stands at. For automatic values, this is what the camera has chosen, if it says so. */
@Composable
private fun valueText(state: CaptureUiState): String {
    val exposure = state.controls.manual.exposure
    val value = when (state.pro.tab) {
        ProTab.BRIGHTNESS ->
            return stringResource(R.string.brightness_value, state.controls.evIndex * (state.lens?.evStep ?: 0f))

        ProTab.WHITE_BALANCE -> return stringResource(R.string.pro_kelvin, state.controls.manual.whiteBalance.kelvin)
        ProTab.ISO -> (exposure?.iso ?: state.readings?.iso)?.let { stringResource(R.string.pro_iso, it) }
        ProTab.SHUTTER -> (exposure?.shutterNs ?: state.readings?.shutterNs)
            ?.let { stringResource(R.string.pro_shutter, shutterText(it)) }

        ProTab.FOCUS -> state.pro.focusPosition?.let { focusText(it) }
    }
    return when {
        !isAutomatic(state) && value != null -> value
        else -> stringResource(R.string.pro_value_auto, value ?: stringResource(tabName(state.pro.tab)))
    }
}

@Composable
private fun focusText(position: Float) = when (val percent = (position * 100).roundToInt()) {
    0 -> stringResource(R.string.pro_focus_near)
    100 -> stringResource(R.string.pro_focus_far)
    else -> stringResource(R.string.pro_focus, percent)
}

@Composable
private fun shutterText(shutterNs: Long) = shutterLabel(shutterNs, LocalConfiguration.current.locales[0])

@StringRes
private fun tabName(tab: ProTab) = when (tab) {
    ProTab.BRIGHTNESS -> R.string.pro_tab_brightness
    ProTab.ISO -> R.string.pro_tab_iso
    ProTab.SHUTTER -> R.string.pro_tab_shutter
    ProTab.FOCUS -> R.string.pro_tab_focus
    ProTab.WHITE_BALANCE -> R.string.pro_tab_white_balance
}

/** Null for a preset that Android does not describe. */
@StringRes
private fun balanceName(awbMode: Int) = when (awbMode) {
    CameraMetadata.CONTROL_AWB_MODE_INCANDESCENT -> R.string.pro_balance_incandescent
    CameraMetadata.CONTROL_AWB_MODE_FLUORESCENT -> R.string.pro_balance_fluorescent
    CameraMetadata.CONTROL_AWB_MODE_WARM_FLUORESCENT -> R.string.pro_balance_warm_fluorescent
    CameraMetadata.CONTROL_AWB_MODE_DAYLIGHT -> R.string.pro_balance_daylight
    CameraMetadata.CONTROL_AWB_MODE_CLOUDY_DAYLIGHT -> R.string.pro_balance_cloudy
    CameraMetadata.CONTROL_AWB_MODE_TWILIGHT -> R.string.pro_balance_twilight
    CameraMetadata.CONTROL_AWB_MODE_SHADE -> R.string.pro_balance_shade
    else -> null
}

private val SCRIM = Color.Black.copy(alpha = 0.5f)

/** The top row, and the zoom sliders, lenses, modes and shutter with the gaps between them. */
private val RESERVED = 464.dp

/** The tabs and enough of the next row to show that there is more. */
private val SMALLEST = 112.dp
