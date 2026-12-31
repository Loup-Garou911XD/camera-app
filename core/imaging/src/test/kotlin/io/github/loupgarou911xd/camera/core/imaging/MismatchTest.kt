// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.core.imaging

import java.util.Random
import kotlin.math.roundToInt
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Test

class MismatchTest {
    private val turns = Turns(lines = (-3..3).map { it * 6.5 })

    /** Nine pixels for each degree. */
    private fun picture(yaw: Double, pitch: Double, noise: Double = 1.0, light: Double = 1.0, seed: Long = 1): Luma {
        val random = Random(seed)
        return Luma(
            WIDTH,
            HEIGHT,
            ByteArray(WIDTH * HEIGHT) {
                val level = turns.trueLuma(yaw + it % WIDTH / 9.0, pitch - it / WIDTH / 9.0)
                (level * light + random.nextGaussian() * noise).roundToInt().coerceIn(0, 255).toByte()
            },
        )
    }

    private fun mismatch(a: Luma, b: Luma) = runBlocking { Mismatch.of(a, b, NoiseModel.estimate(a)) }

    @Test
    fun `the same place fits in any light`() {
        val here = picture(-60.0, 20.0)
        assertTrue(mismatch(here, picture(-60.0, 20.0, seed = 2)) < 0.05)
        assertTrue(mismatch(here, picture(-60.0, 20.0, light = 0.8, seed = 2)) < 0.1)
    }

    @Test
    fun `lines that meet do not hide that all else differs`() {
        val apart = mismatch(picture(-60.0, 20.0), picture(-60.0, 26.5, seed = 2))
        assertTrue("$apart", apart > 0.4)
    }

    @Test
    fun `noise alone is no mismatch`() {
        val dark = Luma(WIDTH, HEIGHT, ByteArray(WIDTH * HEIGHT))
        fun noise(seed: Long) = Random(seed).let { r ->
            Luma(WIDTH, HEIGHT, ByteArray(WIDTH * HEIGHT) { (90 + r.nextGaussian() * 3).roundToInt().toByte() })
        }
        assertTrue(mismatch(noise(1), noise(2)) < 0.02)
        assertTrue(mismatch(dark, dark) == 0f)
    }

    private companion object {
        const val WIDTH = 320
        const val HEIGHT = 288
    }
}
