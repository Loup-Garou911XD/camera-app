// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.feature.capture

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.os.Build
import android.os.CancellationSignal
import android.os.SystemClock
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull

interface LocationSource {
    /** Returns quickly, with null if the place is unknown or may not be read. */
    suspend fun current(): Location?
}

class AndroidLocationSource(private val context: Context) : LocationSource {
    private val manager = context.getSystemService(LocationManager::class.java)

    override suspend fun current(): Location? {
        if (PERMISSIONS.none { context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }) return null
        return try {
            recent() ?: withTimeoutOrNull(TIMEOUT_MS) { fresh() }
        } catch (_: SecurityException) {
            // The permission was taken away while reading.
            null
        }
    }

    @SuppressLint("MissingPermission")
    private fun recent(): Location? = manager.getProviders(true)
        .mapNotNull { manager.getLastKnownLocation(it) }
        .filter { SystemClock.elapsedRealtimeNanos() - it.elapsedRealtimeNanos < MAX_AGE_NS }
        .minByOrNull { it.accuracy }

    @SuppressLint("MissingPermission")
    private suspend fun fresh(): Location? {
        if (Build.VERSION.SDK_INT < 30) return null
        val provider = manager.getProviders(true).firstOrNull { it != LocationManager.PASSIVE_PROVIDER } ?: return null
        return suspendCancellableCoroutine { waiting ->
            val stop = CancellationSignal()
            waiting.invokeOnCancellation { stop.cancel() }
            manager.getCurrentLocation(provider, stop, context.mainExecutor) { waiting.resume(it) }
        }
    }

    private companion object {
        val PERMISSIONS = listOf(
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION,
        )
        val MAX_AGE_NS = TimeUnit.MINUTES.toNanos(2)
        const val TIMEOUT_MS = 1_000L
    }
}
