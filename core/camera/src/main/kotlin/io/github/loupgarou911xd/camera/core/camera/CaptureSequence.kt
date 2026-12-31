// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.core.camera

import android.hardware.camera2.CaptureResult

/**
 * Decides, one preview frame at a time, what must happen before a photo is taken: first focus,
 * then a flash measurement if the flash will fire. Create a new one for each photo. With [isFocusHeld], the
 * preview has been told to lock focus already, and telling it again could start another search.
 */
class CaptureSequence(
    flash: FlashMode,
    canFocus: Boolean,
    manual: ManualControls = ManualControls(),
    private val isFocusHeld: Boolean = false,
) {
    private val waitsForLens = manual.focusDioptres != null

    // Nothing is measured for values that the user has set, or that must stay as they are.
    private val flash = if (manual.exposure == null && !manual.lock) flash else FlashMode.OFF
    private val canFocus = canFocus && manual.focusDioptres == null

    /** Held focus was waited for in vain. */
    var hasGivenUpOnFocus = false
        private set

    enum class Action { LOCK_FOCUS, PRECAPTURE, WAIT, SHOOT }

    private var focusing = isFocusHeld
    private var focused = !this.canFocus
    private var measuring = false
    private var sawMeasurement = false

    /**
     * [af] and [ae] are the states of the newest preview frame, or null if it did not report them.
     * [lensArrived] tells whether the lens has come to rest where the user wants it.
     */
    fun next(af: Int?, ae: Int?, elapsedMs: Long, lensArrived: Boolean = true): Action = when {
        elapsedMs >= TIMEOUT_MS -> {
            hasGivenUpOnFocus = isFocusHeld && !focused && !isFocusSettled(af)
            Action.SHOOT
        }

        waitsForLens && !lensArrived -> Action.WAIT
        !focused && !isFocusSettled(af) -> when {
            focusing || af == CaptureResult.CONTROL_AF_STATE_ACTIVE_SCAN -> Action.WAIT
            else -> Action.LOCK_FOCUS.also { focusing = true }
        }

        else -> {
            focused = true
            measureThenShoot(ae)
        }
    }

    private fun isFocusSettled(af: Int?) = when (af) {
        null,
        CaptureResult.CONTROL_AF_STATE_FOCUSED_LOCKED,
        CaptureResult.CONTROL_AF_STATE_NOT_FOCUSED_LOCKED,
        -> true

        CaptureResult.CONTROL_AF_STATE_PASSIVE_FOCUSED -> !focusing
        else -> false
    }

    private fun measureThenShoot(ae: Int?): Action {
        if (measuring) {
            // Frames from before the measurement still arrive, so wait until it has been seen.
            if (ae == CaptureResult.CONTROL_AE_STATE_PRECAPTURE) {
                sawMeasurement = true
                return Action.WAIT
            }
            return if (sawMeasurement) Action.SHOOT else Action.WAIT
        }
        val willFlash = flash == FlashMode.ON ||
            flash == FlashMode.AUTO && ae == CaptureResult.CONTROL_AE_STATE_FLASH_REQUIRED
        if (!willFlash) return Action.SHOOT
        measuring = true
        return Action.PRECAPTURE
    }

    private companion object {
        const val TIMEOUT_MS = 1_500L
    }
}
