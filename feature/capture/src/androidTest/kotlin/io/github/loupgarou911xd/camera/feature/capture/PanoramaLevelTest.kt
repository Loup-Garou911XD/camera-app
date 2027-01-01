// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.feature.capture

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.loupgarou911xd.camera.core.ui.CameraTheme
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The level line with made-up gravity, on a screen that stays upright however the phone is held. */
@RunWith(AndroidJUnit4::class)
class PanoramaLevelTest {
    @get:Rule
    val compose = createComposeRule()

    private var phoneDegrees by mutableStateOf(0)
    private var gravity by mutableStateOf(Offset.Zero)

    /** Holds the phone at [held] degrees clockwise and leans it by [lean] more. */
    private fun hold(held: Int, lean: Float) {
        val angle = Math.toRadians((held + lean).toDouble())
        phoneDegrees = held
        gravity = Offset((-9.8 * sin(angle)).toFloat(), (9.8 * cos(angle)).toFloat())
        compose.waitForIdle()
    }

    /** The clockwise angle on the screen of what is drawn in [colour], from 0 to 180, and its length. */
    private fun line(colour: Color): Pair<Double, Float> {
        val pixels = compose.onNodeWithTag("level", useUnmergedTree = true).captureToImage().toPixelMap()
        val points = (0 until pixels.height).flatMap { y -> (0 until pixels.width).map { x -> x to y } }
            .filter { (x, y) -> pixels[x, y] == colour }
        assertTrue("Nothing is $colour", points.size > 10)
        val across = points.map { it.first }.average()
        val down = points.map { it.second }.average()
        val angle = 0.5 * atan2(
            2 * points.sumOf { (x, y) -> (x - across) * (y - down) },
            points.sumOf { (x, y) -> (x - across) * (x - across) - (y - down) * (y - down) },
        )
        val length = maxOf(points.maxOf { it.first } - points.minOf { it.first }, points.maxOf { it.second } - points.minOf { it.second })
        return (Math.toDegrees(angle) + 180) % 180 to length / compose.density.density
    }

    private fun assertAngle(name: String, expected: Double, actual: Double) {
        val apart = abs(expected - actual) % 180
        assertTrue("$name: $actual instead of $expected", minOf(apart, 180 - apart) < 2)
    }

    @Test
    fun theLineIsOnTheHorizonAndGreenWhenLevelInEveryHold() {
        compose.setContent {
            CameraTheme {
                val state = PanoramaState(isOffered = true, isRunning = true, advice = Advice(false, null, 60f, Direction.RIGHT, null))
                PanoramaGuide(state, displayDegrees = 0, phoneDegrees, gravity = { gravity })
            }
        }
        for (held in listOf(0, 90, 180, 270)) {
            hold(held, lean = 0f)
            val (level, length) = line(Color.Green)
            assertAngle("Level at $held", (180.0 - held + 180) % 180, level)
            assertEquals("Cut off at $held", 56f, length, 2f)
            for (lean in listOf(10f, -10f)) {
                hold(held, lean)
                assertAngle("$held leaning by $lean", (360.0 - held - lean) % 180, line(Color.White).first)
            }
        }
    }
}
