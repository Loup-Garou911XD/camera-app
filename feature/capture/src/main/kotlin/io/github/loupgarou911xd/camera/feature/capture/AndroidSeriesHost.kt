// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.feature.capture

import android.content.Context
import android.os.BatteryManager
import android.os.Environment
import android.os.PowerManager
import java.io.File
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow

class AndroidSeriesHost(private val context: Context) : SeriesHost {
    private val power = context.getSystemService(PowerManager::class.java)
    private val battery = context.getSystemService(BatteryManager::class.java)

    override val folder get() = File(context.filesDir, "series")

    override val batteryPercent
        get() = battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY).takeIf { it in 0..100 }

    override val isCharging get() = battery.isCharging

    override val freeBytes get() = Environment.getExternalStorageDirectory().usableSpace

    override val turning by lazy { turnSensor(context) }

    override val heatNow get() = heatOf(power.currentThermalStatus)

    override val heat: Flow<Heat> = callbackFlow {
        // Android calls it at once with the present state.
        val listener = PowerManager.OnThermalStatusChangedListener { trySend(heatOf(it)) }
        power.addThermalStatusListener(listener)
        awaitClose { power.removeThermalStatusListener(listener) }
    }

    private fun heatOf(status: Int) = when {
        status >= PowerManager.THERMAL_STATUS_CRITICAL -> Heat.CRITICAL
        status >= PowerManager.THERMAL_STATUS_SEVERE -> Heat.HOT
        else -> Heat.FINE
    }
}
