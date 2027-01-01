// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.core.camera

import android.hardware.camera2.CaptureResult
import io.github.loupgarou911xd.camera.core.camera.CaptureSequence.Action
import org.junit.Assert.assertEquals
import org.junit.Test

class CaptureSequenceTest {
    private val passive = CaptureResult.CONTROL_AF_STATE_PASSIVE_FOCUSED
    private val searching = CaptureResult.CONTROL_AF_STATE_PASSIVE_SCAN
    private val scanning = CaptureResult.CONTROL_AF_STATE_ACTIVE_SCAN
    private val locked = CaptureResult.CONTROL_AF_STATE_FOCUSED_LOCKED
    private val gaveUp = CaptureResult.CONTROL_AF_STATE_NOT_FOCUSED_LOCKED
    private val converged = CaptureResult.CONTROL_AE_STATE_CONVERGED
    private val dark = CaptureResult.CONTROL_AE_STATE_FLASH_REQUIRED
    private val measuring = CaptureResult.CONTROL_AE_STATE_PRECAPTURE

    private fun run(flash: FlashMode, vararg states: Pair<Int?, Int?>, canFocus: Boolean = true): List<Action> {
        val sequence = CaptureSequence(flash, canFocus)
        return states.map { (af, ae) -> sequence.next(af, ae, elapsedMs = 0) }
    }

    @Test
    fun `focused without flash shoots at once`() {
        assertEquals(listOf(Action.SHOOT), run(FlashMode.OFF, passive to converged))
        assertEquals(listOf(Action.SHOOT), run(FlashMode.OFF, passive to dark))
        assertEquals(listOf(Action.SHOOT), run(FlashMode.TORCH, passive to dark))
    }

    @Test
    fun `unfocused locks focus once and waits for the result`() {
        for (end in listOf(locked, gaveUp)) {
            assertEquals(
                listOf(Action.LOCK_FOCUS, Action.WAIT, Action.WAIT, Action.SHOOT),
                run(FlashMode.OFF, searching to converged, searching to converged, scanning to converged, end to converged),
            )
        }
    }

    @Test
    fun `a tapped focus that is still scanning is not restarted`() {
        assertEquals(
            listOf(Action.WAIT, Action.SHOOT),
            run(FlashMode.OFF, scanning to converged, locked to converged),
        )
    }

    @Test
    fun `auto flash measures first only when it is dark`() {
        assertEquals(listOf(Action.SHOOT), run(FlashMode.AUTO, passive to converged))
        assertEquals(
            // The third state is a frame from before the measurement began.
            listOf(Action.PRECAPTURE, Action.WAIT, Action.WAIT, Action.SHOOT),
            run(FlashMode.AUTO, passive to dark, passive to dark, passive to measuring, passive to dark),
        )
    }

    @Test
    fun `forced flash always measures first`() {
        assertEquals(
            listOf(Action.PRECAPTURE, Action.WAIT, Action.SHOOT),
            run(FlashMode.ON, passive to converged, passive to measuring, passive to converged),
        )
    }

    @Test
    fun `fixed focus skips focusing`() {
        assertEquals(listOf(Action.SHOOT), run(FlashMode.OFF, 0 to converged, canFocus = false))
    }

    @Test
    fun `manual focus skips focusing`() {
        val sequence = CaptureSequence(FlashMode.OFF, canFocus = true, ManualControls(focusDioptres = 1f))
        assertEquals(Action.SHOOT, sequence.next(searching, converged, 0))
    }

    @Test
    fun `manual focus waits until the lens has arrived`() {
        val sequence = CaptureSequence(FlashMode.OFF, canFocus = true, ManualControls(focusDioptres = 1f))
        assertEquals(Action.WAIT, sequence.next(searching, converged, 0, lensArrived = false))
        assertEquals(Action.SHOOT, sequence.next(searching, converged, 100, lensArrived = true))
        // Some lenses never say so.
        assertEquals(Action.SHOOT, sequence.next(searching, converged, 1_500, lensArrived = false))
    }

    @Test
    fun `manual exposure skips measuring the flash`() {
        val sequence = CaptureSequence(FlashMode.ON, canFocus = true, ManualControls(ManualExposure(100, 1_000_000)))
        assertEquals(Action.SHOOT, sequence.next(passive, dark, 0))
    }

    @Test
    fun `a locked exposure is not measured again`() {
        val sequence = CaptureSequence(FlashMode.ON, canFocus = true, ManualControls(lock = true))
        assertEquals(Action.SHOOT, sequence.next(passive, dark, 0))
    }

    @Test
    fun `held focus is waited for but never started again`() {
        for (end in listOf(locked, gaveUp)) {
            val sequence = CaptureSequence(FlashMode.OFF, canFocus = true, ManualControls(lock = true), isFocusHeld = true)
            // These frames are from before focus was held.
            for (early in listOf(passive, searching, CaptureResult.CONTROL_AF_STATE_INACTIVE)) {
                assertEquals(Action.WAIT, sequence.next(early, converged, 0))
            }
            assertEquals(Action.SHOOT, sequence.next(end, converged, 100))
        }
    }

    @Test
    fun `it tells when held focus was waited for in vain`() {
        fun sequence(isHeld: Boolean) = CaptureSequence(FlashMode.OFF, canFocus = true, isFocusHeld = isHeld)
        val silent = sequence(isHeld = true)
        assertEquals(Action.WAIT, silent.next(passive, converged, 1_499))
        assertEquals(false, silent.hasGivenUpOnFocus)
        assertEquals(Action.SHOOT, silent.next(passive, converged, 1_500))
        assertEquals(true, silent.hasGivenUpOnFocus)

        val usual = sequence(isHeld = true)
        assertEquals(Action.SHOOT, usual.next(locked, converged, 1_600))
        assertEquals("It had just arrived", false, usual.hasGivenUpOnFocus)
        val searchingAlone = sequence(isHeld = false)
        searchingAlone.next(searching, converged, 1_500)
        assertEquals("Nothing was held", false, searchingAlone.hasGivenUpOnFocus)
    }

    @Test
    fun `missing states count as ready`() {
        assertEquals(listOf(Action.SHOOT), run(FlashMode.AUTO, null to null))
    }

    @Test
    fun `shoots after 1500 ms whatever happens`() {
        val sequence = CaptureSequence(FlashMode.ON, canFocus = true)
        assertEquals(Action.LOCK_FOCUS, sequence.next(searching, dark, 0))
        assertEquals(Action.WAIT, sequence.next(searching, dark, 1_499))
        assertEquals(Action.SHOOT, sequence.next(searching, dark, 1_500))
    }
}
