// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.feature.capture

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

data class ProState(val isOpen: Boolean = false)

interface ProActions

class ProController(@Suppress("unused") private val context: ShotContext) : ProActions {
    val state: StateFlow<ProState> = MutableStateFlow(ProState())
}
