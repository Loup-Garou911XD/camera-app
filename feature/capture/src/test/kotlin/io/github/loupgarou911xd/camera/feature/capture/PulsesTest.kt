// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.feature.capture

import org.junit.Assert.assertEquals
import org.junit.Test

class PulsesTest {
    private val pulses = Pulses()

    private fun next(covered: Float?, isEnding: Boolean = false, isRunning: Boolean = covered != null) = pulses.next(
        PanoramaState(true, isRunning, isEnding, covered?.let { Advice(false, null, it, null, null) }),
    )

    @Test
    fun `every photo is felt once and the end instead of the last one`() {
        val felt = listOf(next(null), next(null, isRunning = true), next(0f), next(50f), next(50f), next(65f), next(180f, isEnding = true), next(null))
        assertEquals(listOf(null, null, null, Pulse.PHOTO, null, Pulse.PHOTO, Pulse.END, null), felt)
    }

    @Test
    fun `a photo is felt even if the moment before it was never shown`() {
        next(null)
        assertEquals(Pulse.PHOTO, next(50f))
        assertEquals("Ended by hand", Pulse.END, next(null))
        assertEquals("The next turn", Pulse.PHOTO, next(50f))
    }

    @Test
    fun `an ordinary photo instead of a turn is not felt`() {
        assertEquals(listOf(null, null, null), listOf(next(null), next(null, isRunning = true), next(null)))
    }

    @Test
    fun `nothing is felt late after coming back`() {
        next(null)
        next(50f)
        pulses.forget()
        assertEquals(null, next(null))
        next(50f)
        pulses.forget()
        assertEquals(null, next(80f))
        assertEquals(Pulse.PHOTO, next(95f))
    }
}
