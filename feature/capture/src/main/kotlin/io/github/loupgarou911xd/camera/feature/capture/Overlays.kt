// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.feature.capture

import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.view.OrientationEventListener
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlin.math.abs

/** Lines that split the picture into thirds. */
@Composable
internal fun Grid(modifier: Modifier = Modifier) = Canvas(modifier) {
    val color = Color.White.copy(alpha = 0.5f)
    for (part in 1..2) {
        val x = size.width * part / 3
        val y = size.height * part / 3
        drawLine(color, Offset(x, 0f), Offset(x, size.height), strokeWidth = 1.dp.toPx())
        drawLine(color, Offset(0f, y), Offset(size.width, y), strokeWidth = 1.dp.toPx())
    }
}

/** Gravity along the phone's edges, or null before it is known. Reading it only while drawing saves the rest the work. */
@Composable
internal fun rememberGravity(): () -> Offset? {
    val context = LocalContext.current
    var gravity by remember { mutableStateOf<Offset?>(null) }
    DisposableEffect(context) {
        val sensors = context.getSystemService(SensorManager::class.java)
        val sensor = sensors.getDefaultSensor(Sensor.TYPE_GRAVITY) ?: sensors.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
        val listener = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent) {
                gravity = Offset(event.values[0], event.values[1])
            }

            override fun onAccuracyChanged(sensor: Sensor, accuracy: Int) = Unit
        }
        sensor?.let { sensors.registerListener(listener, it, SensorManager.SENSOR_DELAY_UI) }
        onDispose { sensors.unregisterListener(listener) }
    }
    return remember { { gravity } }
}

/** A line that stays on the horizon and changes colour when the phone is straight. [part] of the shorter side is its length. */
@Composable
internal fun Level(
    displayDegrees: Int,
    modifier: Modifier = Modifier,
    part: Float = 1 / 3f,
    gravity: () -> Offset? = rememberGravity(),
) {
    Canvas(modifier) {
        val tilt = gravity()?.let { horizonTilt(it.x, it.y, displayDegrees) } ?: return@Canvas
        val color = if (abs(tilt) < 1f) Color.Green else Color.White
        rotate(tilt) {
            val half = size.minDimension * part / 2
            drawLine(
                color,
                Offset(center.x - half, center.y),
                Offset(center.x + half, center.y),
                strokeWidth = 2.dp.toPx(),
            )
        }
    }
}

/** Reports how the phone is held, in quarter turns, even while screen rotation is locked. */
@Composable
internal fun DeviceRotationEffect(onRotation: (Int) -> Unit) {
    val context = LocalContext.current
    val currentOnRotation by rememberUpdatedState(onRotation)
    DisposableEffect(context) {
        val listener = object : OrientationEventListener(context) {
            private var last = 0

            override fun onOrientationChanged(orientation: Int) {
                if (orientation == ORIENTATION_UNKNOWN) return
                last = quarterTurn(orientation, last)
                currentOnRotation(last)
            }
        }
        listener.enable()
        onDispose { listener.disable() }
    }
}
