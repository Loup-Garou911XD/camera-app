// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.core.imaging

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.pow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BrightnessTest {
    private val curve = ToneCurve.gamma(2.2f)

    /** One row of pictures whose values are given in brightness from 0 to 255, with fractions. */
    private fun merged(luma: List<Float>, u: Float = 128f, v: Float = 128f): MergedPicture {
        val width = luma.size
        fun plane(size: Int, value: (Int) -> Float) = ShortArray(size) { Math.round(value(it) * 256).toShort() }
        return MergedPicture(
            width,
            2,
            plane(width * 2) { luma[it % width] },
            plane(width / 2) { u },
            plane(width / 2) { v },
            ByteArray((width + 7) / 8) { 8 },
        )
    }

    private fun row(picture: MergedPicture, gain: Float): List<Triple<Int, Int, Int>> {
        val argb = IntArray(picture.width)
        Brightness(picture, curve, gain).row(0, argb)
        return argb.map { Triple(it shr 16 and 0xFF, it shr 8 and 0xFF, it and 0xFF) }
    }

    /** What a grey value stands for in light, from 0 to 1. */
    private fun light(value: Int) = (value / 255.0).pow(2.2)

    @Test
    fun `black stays black and nothing is clipped`() {
        for (gain in listOf(1f, 2f, 4f)) {
            val grey = row(merged(List(256) { it.toFloat() }), gain).map { it.first }
            assertTrue("$gain: ${grey[0]}", grey[0] <= 2)
            assertTrue("$gain: ${grey[250]}", grey[250] < 255)
            assertEquals("$gain", 255.0, grey[255].toDouble(), 1.0)
            grey.zipWithNext { a, b -> assertTrue("$gain: $a then $b", b >= a) }
        }
    }

    @Test
    fun `middle tones rise by the gain`() {
        for (gain in listOf(1f, 2f, 4f)) for (value in listOf(50, 70, 90)) {
            val after = row(merged(List(16) { value.toFloat() }), gain).first().first
            assertEquals("$gain at $value", light(value) * gain, light(after), light(value) * gain * 0.1)
        }
    }

    @Test
    fun `a soft ramp has no bands`() {
        val values = row(merged(List(4_096) { it / 4_096f * 255 }), 4f).map { it.first }.distinct()
        assertTrue("${values.size} steps", values.size >= 200)
    }

    private fun hue(colour: Triple<Int, Int, Int>): Double {
        val (r, g, b) = colour
        return Math.toDegrees(atan2(kotlin.math.sqrt(3.0) * (g - b), 2.0 * r - g - b))
    }

    @Test
    fun `colours keep their hue, also in lamps`() {
        for (luma in listOf(60f, 120f, 215f)) for ((u, v) in listOf(100f to 150f, 150f to 110f, 118f to 160f)) {
            val before = row(merged(List(16) { luma }, u, v), 1f).first()
            val after = row(merged(List(16) { luma }, u, v), 4f).first()
            val turn = abs((hue(after) - hue(before) + 540) % 360 - 180)
            assertTrue("$luma $u $v: $before became $after, $turn degrees", turn <= 3)
            assertTrue("$luma $u $v is white: $after", after.toList().let { it.max() - it.min() } >= 12)
        }
    }

    @Test
    fun `without gain the picture stays as the camera drew it`() {
        val before = listOf(30f, 90f, 160f, 220f)
        val after = row(merged(before.flatMap { value -> List(4) { value } }, u = 110f, v = 140f), 1f)
        for ((i, luma) in before.withIndex()) {
            val expected = Triple(luma + 1.402f * 12, luma - 0.344f * -18 - 0.714f * 12, luma + 1.772f * -18)
            val (r, g, b) = after[i * 4]
            val off = hypot(hypot(r - expected.first, g - expected.second), b - expected.third)
            assertTrue("$luma: $r $g $b instead of $expected", off <= 12)
        }
    }

    @Test
    fun `a curve from the camera is undone`() {
        val points = floatArrayOf(0f, 0f, 0.25f, 0.5f, 1f, 1f)
        val given = ToneCurve(points)
        assertEquals(0.25f, given.toLinear(127.5f), 0.01f)
        assertEquals(0f, given.toLinear(0f), 0.001f)
        assertEquals(1f, given.toLinear(255f), 0.001f)
        assertEquals(0.625f, given.toLinear(191.25f), 0.01f)
    }

    /** Wide areas, because not every pixel is looked at. */
    private fun grey(vararg values: Float) = merged(List(values.size * 64) { values[it / 64] })

    @Test
    fun `dark pictures are brightened as far as they need it`() {
        // An ordinary evening picture keeps the brightness the camera wanted.
        assertEquals(2f, suitableGain(grey(20f, 60f, 120f, 80f), curve, least = 2f, most = 12f), 0.01f)
        // A nearly black one gets all that is allowed.
        assertEquals(12f, suitableGain(grey(0f, 2f, 5f, 10f), curve, least = 2f, most = 12f), 0.01f)
        // In between, darker pictures get more.
        val gains = listOf(30f, 24f, 18f, 14f).map { suitableGain(grey(it), curve, least = 1f, most = 28f) }
        assertTrue("$gains", gains.zipWithNext().all { (a, b) -> b > a } && gains.first() > 1f && gains.last() < 28f)
    }

    @Test
    fun `a lamp does not keep a dark picture dark`() {
        val withLamp = merged(List(640) { if (it < 13) 250f else 4f })
        assertEquals(12f, suitableGain(withLamp, curve, least = 2f, most = 12f), 0.01f)
    }

    @Test
    fun `lamps keep their shape even when a dark picture is brightened a lot`() {
        for (gain in listOf(12f, 28f)) {
            val grey = row(merged(List(256) { it.toFloat() }), gain).map { it.first }
            assertTrue("$gain: ${grey[0]}", grey[0] <= 2)
            assertTrue("$gain: ${grey[250]}", grey[250] <= 255)
            grey.zipWithNext { a, b -> assertTrue("$gain: $a then $b", b >= a) }
            assertTrue("$gain: a glow of 60 became ${grey[60]}", grey[60] <= 200)
            assertTrue("$gain: 120 became ${grey[120]} and 250 ${grey[250]}", grey[250] - grey[120] >= 14)
            // The dark parts still get what was asked for.
            assertEquals("$gain", light(10) * gain, light(grey[10]), light(10) * gain * 0.2)
        }
    }

    @Test
    fun `more gain never makes anything darker`() {
        val rows = listOf(1f, 2f, 4f, 5f, 8f, 12f, 20f, 28f).map { gain -> row(merged(List(256) { it.toFloat() }), gain).map { it.first } }
        rows.zipWithNext { less, more -> for (i in less.indices) assertTrue("$i: ${less[i]} then ${more[i]}", more[i] >= less[i] - 1) }
    }

    @Test
    fun `the sRGB curve is right at its known points`() {
        val curve = ToneCurve.srgb()
        for ((level, light) in listOf(0f to 0f, 5f to 0.00152f, 10.31f to 0.00313f, 25f to 0.0097f, 128f to 0.2159f, 255f to 1f)) {
            assertEquals("$level", light, curve.toLinear(level), light * 0.03f + 1e-6f)
        }
    }
}
