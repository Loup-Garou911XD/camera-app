// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.core.imaging

import java.util.Random
import kotlin.math.roundToInt
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Test

class DoubtTest {
    private val blinds = Turns(lines = (-9..9).map { it * 3.0 })

    /** Nine pixels for each degree. */
    private fun picture(turns: Turns, yaw: Double, pitch: Double, light: Double = 1.0, seed: Long = 1): Luma {
        val random = Random(seed)
        return Luma(
            WIDTH,
            HEIGHT,
            ByteArray(WIDTH * HEIGHT) {
                // A lens never shows an edge from one pixel to the next.
                val level = (0 until 9).sumOf { i ->
                    turns.trueLuma(yaw + (it % WIDTH + i % 3 * 0.6) / 9, pitch - (it / WIDTH + i / 3 * 0.6) / 9)
                } / 9
                (level * light + random.nextGaussian()).roundToInt().coerceIn(0, 255).toByte()
            },
        )
    }

    private fun doubt(a: Luma, b: Luma) = runBlocking { Doubt.of(a, b, NoiseModel.estimate(a)) }

    @Test
    fun `the same place leaves no doubt, even a little aside or in other light`() {
        val here = picture(blinds, -60.0, 20.0)
        for (there in listOf(picture(blinds, -60.0, 20.0, seed = 2), picture(blinds, -60.05, 20.05), picture(blinds, -60.0, 20.0, 0.9))) {
            val doubt = doubt(here, there)
            assertTrue("$doubt", doubt < 0.2)
        }
    }

    @Test
    fun `one line further the calm parts tell`() {
        val doubt = doubt(picture(blinds, -60.0, 20.0), picture(blinds, -60.0, 23.0, seed = 2))
        assertTrue("$doubt", doubt > 0.3)
    }

    private companion object {
        const val WIDTH = 320
        const val HEIGHT = 288
    }
}
