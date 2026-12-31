// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.core.imaging

import kotlin.math.atan2
import kotlin.math.hypot
import org.junit.Assert.assertEquals
import org.junit.Test

class TurnFitTest {
    private val first = Attitude.of(0f, 3f, 91f)
    private val second = Attitude.of(12f, 4f, 89f)

    /** Where a point of a photo is, for somebody who thinks that it was taken like this. */
    private fun place(view: View, x: Double, y: Double): Pair<Double, Double> {
        val m = view.attitude.matrix
        val right = x / view.focalPixels
        val up = y / view.focalPixels
        val (east, high, north) = List(3) { m[it * 3] * right + m[it * 3 + 1] * up + m[it * 3 + 2] }
        return atan2(east, north) to high / hypot(east, north)
    }

    /** Where the second photo shows what the first shows at a point, with the true lens. */
    private fun other(x: Double, y: Double): Pair<Double, Double> {
        val a = first.matrix
        val b = second.matrix
        val room = List(3) { a[it * 3] * x / LENS + a[it * 3 + 1] * y / LENS + a[it * 3 + 2] }
        val (right, up, ahead) = List(3) { i -> (0..2).sumOf { b[it * 3 + i] * room[it] } }
        return right / ahead * LENS to up / ahead * LENS
    }

    private fun fit(lens: Float, sureness: (Int) -> Double, wrong: Int = 0): Fitted {
        val guess = View(Attitude.of(13f, 2.5f, 90.5f), lens)
        val points = (-4..4).flatMap { y -> (-6..6).map { x -> x * 50.0 to y * 50.0 } }
        val fit = TurnFit(points.size)
        for ((i, point) in points.withIndex()) {
            val (yaw, height) = place(View(first, lens), point.first, point.second)
            val (x, y) = other(point.first, point.second)
            val (toYaw, toHeight) = place(guess, x, y)
            fit.fromYaw[i] = yaw
            fit.fromHeight[i] = height
            fit.toYaw[i] = toYaw + if (i < wrong) 0.05 else 0.0
            fit.toHeight[i] = toHeight
            fit.xx[i] = sureness(i)
            fit.yy[i] = sureness(i)
        }
        return fit.fit(View(first, lens), guess, guess, 2_500.0, 1.0 / LENS, loose = 12.0)
    }

    @Test
    fun `places tell the attitude and the lens`() {
        for (wrong in listOf(0, 20)) for (lens in listOf(1f, 0.98f, 1.02f)) {
            val found = fit(LENS * lens, { 6.0 }, wrong).view
            // After one step the lens is nearly right, and a second begins from there.
            assertEquals("Lens $lens, $wrong wrong", LENS, found.focalPixels, LENS * 0.004f)
            assertEquals(12f, found.attitude.yaw, 0.15f)
            assertEquals(4f, found.attitude.pitch, 0.05f)
            assertEquals(89f, found.attitude.roll, 0.05f)
        }
    }

    @Test
    fun `without places the motion data decide`() {
        val found = fit(LENS, { 0.0 }).view
        assertEquals(13f, found.attitude.yaw, 0.001f)
        assertEquals(2.5f, found.attitude.pitch, 0.001f)
        assertEquals(90.5f, found.attitude.roll, 0.001f)
        assertEquals(LENS, found.focalPixels, 0.01f)
    }

    private companion object {
        const val LENS = 554f
    }
}
