// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.feature.capture

import android.view.KeyEvent
import io.github.loupgarou911xd.camera.core.settings.VolumeKeyAction
import kotlinx.coroutines.CoroutineScope

internal class HardwareKeys(@Suppress("unused") private val scope: CoroutineScope) {
    /** Returns false if the system should handle the key. */
    fun onKey(event: KeyEvent, state: CaptureUiState, actions: CaptureActions): Boolean =
        onVolumeKey(event, state, actions)

    private fun onVolumeKey(event: KeyEvent, state: CaptureUiState, actions: CaptureActions): Boolean {
        val up = event.keyCode == KeyEvent.KEYCODE_VOLUME_UP
        if (!up && event.keyCode != KeyEvent.KEYCODE_VOLUME_DOWN) return false
        val pressed = event.action == KeyEvent.ACTION_DOWN
        when (state.settings.volumeKeys) {
            VolumeKeyAction.SYSTEM -> return false
            VolumeKeyAction.SHUTTER -> if (pressed && event.repeatCount == 0) actions.onShutter()
            VolumeKeyAction.ZOOM -> if (pressed) actions.onZoom(state.controls.zoom * if (up) 1.1f else 1 / 1.1f)
        }
        return true
    }
}
