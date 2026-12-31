// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.feature.capture

import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleStartEffect
import io.github.loupgarou911xd.camera.core.settings.MergeChoice

/** Chooses when night photos are taken. Lit while the next photo will be one. */
@Composable
internal fun MergeButton(state: CaptureUiState, actions: MergeActions) {
    if (!state.merge.isOffered) return
    ChoiceMenu(
        icon = if (state.merge.isActive) R.drawable.ic_moon else R.drawable.ic_moon_outline,
        label = if (state.merge.isActive) R.string.night_label_active else R.string.night_label,
        options = MergeChoice.entries,
        selected = state.settings.merge,
        name = { stringResource(nightName(it)) },
        onSelect = actions::onMerge,
        enabled = !state.isOccupied,
        isLit = state.merge.isActive,
    )
}

/** Shown while the shots are taken. */
@Composable
internal fun MergeProgress(progress: Float, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier.background(Color.Black.copy(alpha = 0.5f), MaterialTheme.shapes.large).padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        CircularProgressIndicator(progress = { progress }, Modifier.size(64.dp), color = Color.White)
        Text(
            stringResource(R.string.night_hold_still),
            color = Color.White,
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Assertive },
        )
    }
}

/** Listens to how calmly the phone is held while a night photo may come. */
@Composable
internal fun MergeEffects(state: CaptureUiState, actions: MergeActions) {
    if (!state.merge.isActive) return
    val context = LocalContext.current
    LifecycleStartEffect(context, actions) {
        val sensors = context.getSystemService(SensorManager::class.java)
        val listener = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent) {
                val (x, y, z) = event.values
                actions.onGyroscope(x, y, z, event.timestamp)
            }

            override fun onAccuracyChanged(sensor: Sensor, accuracy: Int) = Unit
        }
        sensors.getDefaultSensor(Sensor.TYPE_GYROSCOPE)
            ?.let { sensors.registerListener(listener, it, SensorManager.SENSOR_DELAY_GAME) }
        onStopOrDispose { sensors.unregisterListener(listener) }
    }
}

@StringRes
private fun nightName(choice: MergeChoice) = when (choice) {
    MergeChoice.AUTO -> R.string.night_auto
    MergeChoice.NIGHT -> R.string.night_on
    MergeChoice.HDR -> R.string.merge_hdr
    MergeChoice.OFF -> R.string.off
}
