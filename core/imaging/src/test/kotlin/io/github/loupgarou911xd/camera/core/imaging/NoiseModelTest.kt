// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.core.imaging

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NoiseModelTest {
    @Test
    fun `noise is estimated at every brightness`() = runBlocking {
        for (scale in listOf(0.5, 1.0)) {
            val model = NoiseModel.estimate(Pyramid.of(Scenes().shot(noise = scale, seed = 3)).levels[0])
            for (luma in listOf(12, 50, 90)) {
                val truth = Scenes.deviation(luma.toDouble()) * scale
                assertEquals("$scale at $luma", truth, model.at(luma).toDouble(), truth * 0.2)
            }
        }
    }

    @Test
    fun `a sharp shot beats a shaken one`() = runBlocking {
        val scenes = Scenes()
        val sharp = Pyramid.of(scenes.shot(seed = 4))
        val shaken = Pyramid.of(scenes.shot(seed = 5, smear = 4.0))
        assertTrue("${sharpness(sharp)} and ${sharpness(shaken)}", sharpness(sharp) > sharpness(shaken) * 1.05)
    }
}
