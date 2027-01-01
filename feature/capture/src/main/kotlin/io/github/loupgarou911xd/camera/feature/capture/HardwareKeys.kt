// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.feature.capture

import android.view.KeyEvent
import io.github.loupgarou911xd.camera.core.camera.CaptureMode
import io.github.loupgarou911xd.camera.core.settings.VolumeKeyAction
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

internal class HardwareKeys(private val scope: CoroutineScope) {
    private var presses = 0
    private var waiting: Job? = null

    /** Returns false if the system should handle the key. */
    fun onKey(event: KeyEvent, state: CaptureUiState, actions: CaptureActions): Boolean =
        onKey(event.keyCode, event.action == KeyEvent.ACTION_DOWN, event.repeatCount > 0, state, actions)

    /** Without Android's event, which only a phone can create. */
    fun onKey(code: Int, isDown: Boolean, isRepeat: Boolean, state: CaptureUiState, actions: CaptureActions): Boolean =
        when (code) {
            KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.KEYCODE_VOLUME_DOWN ->
                onVolumeKey(code == KeyEvent.KEYCODE_VOLUME_UP, isDown, isRepeat, state, actions)

            KeyEvent.KEYCODE_HEADSETHOOK -> onHeadsetButton(isDown && !isRepeat, state, actions)
            else -> false
        }

    /** Several quick presses often mean something else, such as the next song, so the first one has to wait. */
    private fun onHeadsetButton(isPressed: Boolean, state: CaptureUiState, actions: CaptureActions): Boolean {
        if (!state.settings.headsetShutter) return false
        if (!isPressed) return true
        presses++
        waiting?.cancel()
        waiting = scope.launch {
            delay(NEXT_PRESS_MS)
            val isSingle = presses == 1
            presses = 0
            if (isSingle) actions.onShutter()
        }
        return true
    }

    private fun onVolumeKey(
        up: Boolean,
        isDown: Boolean,
        isRepeat: Boolean,
        state: CaptureUiState,
        actions: CaptureActions,
    ): Boolean {
        when (state.settings.volumeKeys) {
            VolumeKeyAction.SYSTEM -> return false
            VolumeKeyAction.SHUTTER -> if (isDown && !isRepeat) actions.onShutter()
            // A panorama has no zoom.
            VolumeKeyAction.ZOOM -> if (isDown && state.mode != CaptureMode.PANORAMA) {
                actions.onZoom(state.controls.zoom * if (up) 1.1f else 1 / 1.1f)
            }
        }
        return true
    }

    private companion object {
        const val NEXT_PRESS_MS = 300L
    }
}
