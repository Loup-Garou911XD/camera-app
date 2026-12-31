// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.feature.capture

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

data class AidState(val unavailable: Boolean = false)

interface AidActions

class AidsController(@Suppress("unused") private val context: ShotContext) : AidActions {
    val state: StateFlow<AidState> = MutableStateFlow(AidState())

    /** How far a photo taken now must turn clockwise to be level, or null if it should stay as it is. */
    fun tiltForPhoto(): Float? = null
}
