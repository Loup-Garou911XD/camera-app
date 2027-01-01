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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleStartEffect
import io.github.loupgarou911xd.camera.core.settings.MergeChoice
import kotlinx.coroutines.delay

private const val NOTICEABLE_MS = 500L

/** Chooses when several shots are merged. Lit while the next photo will be a night or HDR photo, and shows which. */
@Composable
internal fun MergeButton(state: CaptureUiState, actions: MergeActions) {
    if (!state.merge.isOffered) return
    val seconds = state.merge.seconds
    ChoiceMenu(
        icon = when (state.merge.next) {
            MergeKind.NIGHT -> R.drawable.ic_moon
            MergeKind.HDR -> R.drawable.ic_hdr
            null -> if (state.settings.merge == MergeChoice.HDR) R.drawable.ic_hdr else R.drawable.ic_moon_outline
        },
        label = { choice ->
            when (state.merge.next) {
                MergeKind.NIGHT ->
                    if (seconds == null) stringResource(R.string.merge_label_night, choice)
                    else pluralStringResource(R.plurals.merge_label_night_time, seconds, choice, seconds)

                MergeKind.HDR -> stringResource(R.string.merge_label_hdr, choice)
                null -> stringResource(R.string.merge_label, choice)
            }
        },
        options = MergeChoice.entries,
        selected = state.settings.merge,
        name = { stringResource(choiceName(it)) },
        // TalkBack would read "hdr" as a word.
        keepsCase = true,
        onSelect = actions::onMerge,
        enabled = !state.isOccupied,
        isLit = state.merge.isActive,
        note = seconds?.let { stringResource(R.string.merge_seconds, it) },
    )
}

/** Shown while the shots are taken, unless they are over before anybody could read it. */
@Composable
internal fun MergeProgress(progress: Float, modifier: Modifier = Modifier) {
    var takesLong by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        delay(NOTICEABLE_MS)
        takesLong = true
    }
    if (!takesLong) return
    Column(
        modifier = modifier.background(Color.Black.copy(alpha = 0.5f), MaterialTheme.shapes.large).padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        CircularProgressIndicator(progress = { progress }, Modifier.size(64.dp), color = Color.White)
        Text(
            stringResource(R.string.merge_hold_still),
            color = Color.White,
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Assertive },
        )
    }
}

/** Listens to how calmly the phone is held while shots may come. */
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
private fun choiceName(choice: MergeChoice) = when (choice) {
    MergeChoice.AUTO -> R.string.merge_auto
    MergeChoice.NIGHT -> R.string.merge_night
    MergeChoice.HDR -> R.string.merge_hdr
    MergeChoice.OFF -> R.string.off
}
