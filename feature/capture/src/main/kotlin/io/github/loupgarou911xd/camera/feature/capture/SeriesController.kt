// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.feature.capture

import io.github.loupgarou911xd.camera.core.settings.AppSettings
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

data class SeriesState(val isRunning: Boolean = false)

interface SeriesActions

class SeriesController(@Suppress("unused") private val context: ShotContext) : SeriesActions {
    val state: StateFlow<SeriesState> = MutableStateFlow(SeriesState())

    /** Whether the shutter starts a series instead of taking one photo. */
    @Suppress("UNUSED_PARAMETER")
    fun takesOver(settings: AppSettings): Boolean = false

    /** Runs the whole series. It is never cancelled: [stop] ends it, and what was taken is kept. */
    @Suppress("UNUSED_PARAMETER")
    suspend fun run(settings: AppSettings) = Unit

    /** Does nothing if no series is running. */
    fun stop() = Unit
}
