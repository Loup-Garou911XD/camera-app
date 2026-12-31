// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.core.imaging

import kotlin.math.abs
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Test

class LightMapTest {
    private val room = Room(hasClouds = false)

    private fun map(stops: Int) = runBlocking {
        val shot = room.shot(stops, noise = 0.0)
        LightMap.of(Merger(shot, Pyramid.of(shot)).finish(), ToneCurve.gamma(2.2f))
    }

    @Test
    fun `follows a strong edge`() {
        val map = map(stops = 3)
        for (y in 130..210 step 20) for (x in listOf(room.window.first - 8, room.window.first + 8)) {
            val light = room.light(x.toDouble(), y.toDouble()) / 8
            assertTrue("$x: ${map.at(x, y)} instead of $light", abs(map.at(x, y) / light - 1) <= 0.2)
        }
    }

    @Test
    fun `is smooth within an area`() {
        val map = map(stops = 1)
        // One level more is up to 20 percent more light here. Little of that may be left.
        for (y in 80..200 step 40) for (x in 60..300) {
            val change = map.at(x + 1, y) / map.at(x, y) - 1
            assertTrue("$x: $change", abs(change) <= 0.05)
        }
    }
}
