// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.core.imaging

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.sqrt
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MergerTest {
    private val scenes = Scenes()
    private val clean = scenes.shot(noise = 0.0)

    private fun merge(base: YuvPicture, others: List<YuvPicture>): MergedPicture = runBlocking {
        val pyramid = Pyramid.of(base)
        val merger = Merger(base, pyramid)
        for (other in others) merger.add(other, Pyramid.of(other))
        merger.finish()
    }

    private fun YuvPicture.luma(x: Int, y: Int) = (this.y.get(y * yStride + x).toInt() and 0xFF).toDouble()

    private fun MergedPicture.luma(x: Int, y: Int) = (this.y[y * width + x].toInt() and 0xFFFF) / 256.0

    /** The typical distance from the clean picture, away from the border. */
    private fun error(clean: YuvPicture, where: (Int, Int) -> Boolean = { _, _ -> true }, value: (Int, Int) -> Double): Double {
        var sum = 0.0
        var count = 0
        for (y in 24 until clean.height - 24) for (x in 24 until clean.width - 24) {
            if (!where(x, y)) continue
            val d = value(x, y) - clean.luma(x, y)
            sum += d * d
            count++
        }
        return sqrt(sum / count)
    }

    @Test
    fun `eight still shots leave little noise`() {
        val shots = List(8) { scenes.shot(seed = 20L + it) }
        val merged = merge(shots[0], shots.drop(1))
        val before = error(clean) { x, y -> shots[0].luma(x, y) }
        val after = error(clean) { x, y -> merged.luma(x, y) }
        assertTrue("$after of $before", after <= before * 0.40)
    }

    @Test
    fun `colour gets cleaner too`() {
        val shots = List(8) { scenes.shot(seed = 20L + it) }
        val merged = merge(shots[0], shots.drop(1))
        fun error(value: (Int) -> Double): Double {
            var sum = 0.0
            for (y in 12 until 228) for (x in 12 until 308) {
                val d = value(y * 320 + x) - (clean.v.get(y * clean.uvStride + x * 2).toInt() and 0xFF)
                sum += d * d
            }
            return sqrt(sum)
        }
        val before = error { (shots[0].v.get(it / 320 * shots[0].uvStride + it % 320 * 2).toInt() and 0xFF).toDouble() }
        val after = error { (merged.v[it].toInt() and 0xFFFF) / 256.0 }
        assertTrue("$after of $before", after <= before * 0.45)
    }

    @Test
    fun `a shaking hand costs little of that`() {
        val poses = listOf(
            Pose(), Pose(2.3, -1.1, 0.1), Pose(5.6, 3.2, 0.2), Pose(9.1, 1.4, -0.1),
            Pose(12.7, -4.8, 0.3), Pose(8.2, -9.9, 0.4), Pose(3.5, -14.2, 0.2), Pose(-2.4, -11.0, 0.0),
        )
        val shots = poses.mapIndexed { i, pose -> scenes.shot(pose, seed = 40L + i) }
        val merged = merge(shots[0], shots.drop(1))
        val before = error(clean) { x, y -> shots[0].luma(x, y) }
        val after = error(clean) { x, y -> merged.luma(x, y) }
        assertTrue("$after of $before", after <= before * 0.45)
    }

    private val radius = 34.0
    private fun disc(number: Int) = Disc(200.0 + 40 * number, 330.0, radius)

    @Test
    fun `something that moves appears only once`() {
        val shots = List(8) { scenes.shot(seed = 60L + it, disc = disc(it)) }
        val merged = merge(shots[0], shots.drop(1))
        val truth = scenes.shot(noise = 0.0, disc = disc(0))

        val inDisc = error(truth, { x, y -> hypot(x - 200.0, y - 330.0) < radius - 3 }) { x, y -> merged.luma(x, y) }
        val discNoise = Scenes.deviation(170.0)
        assertTrue("The disc is off by $inDisc, its noise is $discNoise", inDisc <= discNoise * 1.1)
        // Averages of small areas show a faint second outline far better than single pixels.
        var worst = 0.0
        for (cy in 280..380 step 8) for (cx in 280..560 step 8) {
            var sum = 0.0
            for (y in cy until cy + 8) for (x in cx until cx + 8) sum += merged.luma(x, y) - truth.luma(x, y)
            worst = maxOf(worst, abs(sum / 64))
        }
        assertTrue("Something is left behind the disc: $worst", worst <= 4.5)
    }

    @Test
    fun `something that differs only in colour leaves no colour behind`() {
        fun red(number: Int) = disc(number).copy(brightness = null, tint = 45.0)
        val shots = List(8) { scenes.shot(seed = 60L + it, disc = red(it)) }
        val merged = merge(shots[0], shots.drop(1))
        val truth = scenes.shot(noise = 0.0, disc = red(0))
        var worst = 0.0
        for (cy in 140..190 step 4) for (cx in 70..280 step 4) {
            var sum = 0.0
            for (y in cy until cy + 4) for (x in cx until cx + 4) {
                sum += (merged.v[y * (merged.width / 2) + x].toInt() and 0xFFFF) / 256.0 -
                    (truth.v.get(y * truth.uvStride + x * truth.uvPixelStride).toInt() and 0xFF)
            }
            worst = maxOf(worst, abs(sum / 16))
        }
        assertTrue("The colour is off by $worst", worst <= 6)
    }

    /** In deep darkness, real shots have far more noise in their colours than brightness lets expect. */
    @Test
    fun `strong colour noise is not taken for movement`() {
        val merged = merge(scenes.shot(seed = 70, colourNoise = 2.5), List(7) { scenes.shot(seed = 71L + it, colourNoise = 2.5) })
        assertTrue("Only ${merged.support.average()} of 8 shots count", merged.support.average() >= 7.5)
    }

    @Test
    fun `the edge of what moves is as clean as in the base`() {
        val shots = List(8) { scenes.shot(seed = 60L + it, disc = disc(it)) }
        val merged = merge(shots[0], shots.drop(1))
        val truth = scenes.shot(noise = 0.0, disc = disc(0))
        val ring = { x: Int, y: Int -> abs(hypot(x - 200.0, y - 330.0) - radius) < 12 }
        val before = error(truth, ring) { x, y -> shots[0].luma(x, y) }
        val after = error(truth, ring) { x, y -> merged.luma(x, y) }
        assertTrue("$after against $before", after <= before * 1.05)
    }

    @Test
    fun `a completely different shot changes nothing`() {
        val base = scenes.shot(seed = 80)
        val alone = merge(base, emptyList())
        val merged = merge(base, listOf(scenes.shot(Pose(310.0, 190.0, 40.0), seed = 81)))
        // The dark sky fits by chance and may be used.
        val beyondSky = { x: Int, y: Int -> x > scenes.skyWidth + 40 || y > scenes.skyHeight + 40 }
        val before = error(clean, beyondSky) { x, y -> alone.luma(x, y) }
        val after = error(clean, beyondSky) { x, y -> merged.luma(x, y) }
        assertTrue("$after against $before", after <= before * 1.03)
    }

    @Test
    fun `one shot alone stays as it is`() {
        val base = scenes.shot(seed = 90)
        val merged = merge(base, emptyList())
        for (y in 0 until 480 step 7) for (x in 0 until 640 step 5) assertEquals(base.luma(x, y), merged.luma(x, y), 0.01)
        assertEquals(1, merged.support.max().toInt())
    }

    @Test
    fun `without memory for smoothing the merged picture is kept as it is`() {
        val shots = List(6) { scenes.shot(seed = 80L + it, disc = disc(it)) }
        fun merged(copy: (ShortArray) -> ShortArray) = runBlocking {
            val merger = Merger(shots[0], Pyramid.of(shots[0]), copy = copy)
            for (shot in shots.drop(1)) merger.add(shot, Pyramid.of(shot))
            merger.finish()
        }
        // Where something moved, few shots count, so there is something to smooth.
        var copies = 0
        val whole = merged { copies++; it.copyOf() }
        val lacking = merged { throw OutOfMemoryError("test") }
        assertTrue(copies > 0)
        assertEquals(whole.width to whole.height, lacking.width to lacking.height)
        assertTrue(whole.support.contentEquals(lacking.support))
    }
}
