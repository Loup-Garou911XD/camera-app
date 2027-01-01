// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.feature.capture

import android.graphics.Bitmap
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import androidx.annotation.StringRes
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleStartEffect
import io.github.loupgarou911xd.camera.core.camera.Facing
import io.github.loupgarou911xd.camera.core.camera.outputRotation

private class Aid(
    @StringRes val name: Int,
    @StringRes val summary: Int,
    val isOn: Boolean,
    val onChange: (Boolean) -> Unit,
)

private fun offeredAids(state: CaptureUiState, actions: AidActions) = listOfNotNull(
    Aid(R.string.aid_histogram, R.string.aid_histogram_summary, state.settings.histogram, actions::onHistogram),
    if (state.lens?.canPeak == true) {
        Aid(R.string.aid_peaking, R.string.aid_peaking_summary, state.settings.peaking, actions::onPeaking)
    } else {
        null
    },
    Aid(R.string.aid_zebra, R.string.aid_zebra_summary, state.settings.zebra, actions::onZebra),
)

/** Opens the list of aids. Sits in the top row in photo modes. */
@Composable
internal fun AidsButton(state: CaptureUiState, actions: AidActions) {
    var open by remember { mutableStateOf(false) }
    val aids = offeredAids(state, actions)
    val inUse = aids.filter { it.isOn }.map { stringResource(it.name) }
    val locale = LocalConfiguration.current.locales[0]
    val summary = when {
        state.aids.unavailable -> stringResource(R.string.aids_not_available)
        inUse.isEmpty() -> stringResource(R.string.aids_off)
        else -> inUse.joinToString().lowercase(locale)
    }
    // The camera cannot be set up again in the middle of a series or a long exposure.
    val enabled = !state.isOccupied
    LaunchedEffect(enabled) { if (!enabled) open = false }
    Box {
        IconButton(
            onClick = { open = true },
            enabled = enabled,
            modifier = Modifier.size(48.dp).alpha(if (enabled) 1f else 0.4f).background(SCRIM, CircleShape),
        ) {
            Icon(painterResource(R.drawable.ic_aids), stringResource(R.string.aids_label, summary), tint = Color.White)
        }
        DropdownMenu(expanded = open && enabled, onDismissRequest = { open = false }) {
            if (state.aids.unavailable) {
                Text(
                    stringResource(R.string.aids_refused),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.widthIn(max = 280.dp).padding(horizontal = 12.dp, vertical = 8.dp),
                )
            }
            for (aid in aids) AidEntry(aid)
        }
    }
}

/** The menu stays open, so that several can be chosen and a refusal is seen at once. */
@Composable
private fun AidEntry(aid: Aid) {
    DropdownMenuItem(
        text = {
            Column(Modifier.padding(vertical = 8.dp)) {
                Text(stringResource(aid.name))
                Text(stringResource(aid.summary), style = MaterialTheme.typography.bodySmall)
            }
        },
        onClick = { aid.onChange(!aid.isOn) },
        modifier = Modifier.semantics {
            role = Role.Checkbox
            toggleableState = ToggleableState(aid.isOn)
        },
        trailingIcon = { if (aid.isOn) Icon(painterResource(R.drawable.ic_check), contentDescription = null) },
    )
}

/** Covers exactly the preview. */
@Composable
internal fun AidsOverlay(state: CaptureUiState, displayDegrees: Int, modifier: Modifier = Modifier) {
    val lens = state.lens ?: return
    // The preview pauses during star trails, so what the aids saw last is out of date.
    if (state.series.trail != null) return
    BoxWithConstraints(modifier) {
        state.aids.marks?.let {
            // The display turns against the phone, so that its picture stays upright.
            val turn = outputRotation(lens.sensorOrientation, (360 - displayDegrees) % 360, lens.facing)
            Marks(it, turn, mirrored = lens.facing == Facing.FRONT, Modifier.fillMaxSize())
        }
        // The guide of a panorama needs the room on a small screen, and the exposure is fixed by then.
        state.aids.histogram?.takeIf { !state.panorama.isRunning }?.let {
            // Away from the top row and the shutter, and always at the same place on the phone.
            val corner = when {
                maxWidth <= maxHeight -> AbsoluteAlignment.TopLeft
                displayDegrees == 270 -> AbsoluteAlignment.TopRight
                else -> AbsoluteAlignment.BottomLeft
            }
            Histogram(it, Modifier.align(corner).padding(8.dp))
        }
    }
}

/** Draws [marks] turned clockwise by [turn] degrees and then flipped if [mirrored], like the preview. */
@Composable
private fun Marks(marks: MarkedPicture, turn: Int, mirrored: Boolean, modifier: Modifier) {
    val picture = remember(marks) {
        Bitmap.createBitmap(marks.pixels, marks.width, marks.height, Bitmap.Config.ARGB_8888).asImageBitmap()
    }
    Canvas(modifier) {
        val turned = if (turn % 180 == 0) size else Size(size.height, size.width)
        withTransform({
            translate(center.x, center.y)
            if (mirrored) scale(-1f, 1f, Offset.Zero)
            rotate(turn.toFloat(), Offset.Zero)
            scale(turned.width / marks.width, turned.height / marks.height, Offset.Zero)
        }) {
            drawImage(picture, Offset(-marks.width / 2f, -marks.height / 2f))
        }
    }
}

@Composable
private fun Histogram(bins: IntArray, modifier: Modifier) {
    val label = stringResource(R.string.aid_histogram_picture)
    Canvas(modifier.size(112.dp, HISTOGRAM_HEIGHT).background(SCRIM).padding(4.dp).semantics { contentDescription = label }) {
        // Pure black and white often fill far more than the rest, which would then be too flat to read.
        val tallest = (1 until bins.lastIndex).maxOf { bins[it] }.coerceAtLeast(1)
        val step = size.width / bins.size
        for ((i, count) in bins.withIndex()) {
            val height = size.height * (count.toFloat() / tallest).coerceAtMost(1f)
            drawRect(Color.White, Offset(i * step, size.height - height), Size(step, height))
        }
    }
}

/** Sensors that the aids listen to while the screen is shown. */
@Composable
internal fun AidsEffects(state: CaptureUiState, actions: AidActions) {
    if (!state.settings.autoLevel || !state.mode.takesPhotos) return
    val context = LocalContext.current
    LifecycleStartEffect(context, actions) {
        val sensors = context.getSystemService(SensorManager::class.java)
        val sensor = sensors.getDefaultSensor(Sensor.TYPE_GRAVITY) ?: sensors.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
        val listener = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent) {
                val (x, y, z) = event.values
                actions.onGravity(Gravity(x, y, z))
            }

            override fun onAccuracyChanged(sensor: Sensor, accuracy: Int) = Unit
        }
        sensor?.let { sensors.registerListener(listener, it, SensorManager.SENSOR_DELAY_UI) }
        onStopOrDispose {
            sensors.unregisterListener(listener)
            actions.onGravity(null)
        }
    }
}

/** Without the 8 dp around it. */
internal val HISTOGRAM_HEIGHT = 56.dp

private val SCRIM = Color.Black.copy(alpha = 0.5f)
