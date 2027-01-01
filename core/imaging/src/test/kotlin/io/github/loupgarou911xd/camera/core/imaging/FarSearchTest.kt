// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.core.imaging

import kotlin.math.abs
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FarSearchTest {
    private val turns = Turns()
    private val placer = Placer(Cylinder(turns.focalPixels.toFloat(), 480, 0f))

    /** What a photo at [yaw] shows, drawn as if it was taken at [said]. */
    private suspend fun copy(yaw: Float, said: Float): Placer.Copy {
        val photo = turns.shot(Attitude.of(yaw, 0f, 0f), noise = 0.15, darkCorners = 0.1)
        return placer.draw(placer.smaller(photo), View(Attitude.of(said, 0f, 0f), turns.focalPixels.toFloat()))
    }

    private fun find(yaw: Float, said: Float) = runBlocking {
        FarSearch(copy(0f, 0f), SHRINK).find(listOf(copy(yaw, said)), REACH, most = 32)
    }

    @Test
    fun `it finds how far the motion data are off`() {
        val best = find(yaw = 12f, said = 9f).first()
        val degree = Math.toRadians(1.0) * turns.focalPixels
        assertTrue("${best.dx / degree} degrees", abs(best.dx / degree - 3) < 0.6)
        assertEquals(0, best.dy)
    }

    @Test
    fun `a photo of something else fits nowhere`() {
        for (yaw in listOf(-150f, -80f, 50f, 70f, 110f)) assertEquals("At $yaw", 0, find(yaw, said = 12f).size)
    }

    private companion object {
        const val SHRINK = 4

        /** About six degrees. */
        const val REACH = 58
    }
}
