// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.feature.capture

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import io.github.loupgarou911xd.camera.core.imaging.Attitude
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.callbackFlow

/** How an upright phone's back camera is held at [timeNs], on the clock since the phone was started. */
class Turned(val attitude: Attitude, val timeNs: Long)

/**
 * Follows how the phone is turned, or null without a gyroscope. The compass is left out, because metal nearby
 * would bend the turn. The flow ends if the phone refuses to tell. A slow collector misses the oldest values.
 */
fun turnSensor(context: Context): Flow<Turned>? {
    val sensors = context.getSystemService(SensorManager::class.java)
    if (sensors.getDefaultSensor(Sensor.TYPE_GYROSCOPE) == null) return null
    val sensor = sensors.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR) ?: return null
    return callbackFlow {
        val listener = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent) {
                trySend(Turned(attitudeOf(event.values), event.timestamp))
            }

            override fun onAccuracyChanged(sensor: Sensor, accuracy: Int) = Unit
        }
        if (!sensors.registerListener(listener, sensor, SensorManager.SENSOR_DELAY_GAME)) close()
        awaitClose { sensors.unregisterListener(listener) }
    }.buffer(KEPT, BufferOverflow.DROP_OLDEST)
}

/** A little more than a second. */
private const val KEPT = 64

private fun attitudeOf(rotation: FloatArray): Attitude {
    // Turns right, up and towards the user into right, ahead and up. The camera looks away from the user.
    val r = FloatArray(9).also { SensorManager.getRotationMatrixFromVector(it, rotation) }
    return Attitude(floatArrayOf(r[0], r[1], -r[2], r[6], r[7], -r[8], r[3], r[4], -r[5]))
}
