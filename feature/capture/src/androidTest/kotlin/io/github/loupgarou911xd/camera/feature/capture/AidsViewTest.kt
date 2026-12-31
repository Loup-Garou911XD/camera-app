// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.feature.capture

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.DeviceConfigurationOverride
import androidx.compose.ui.test.FontScale
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.loupgarou911xd.camera.core.camera.CaptureMode
import io.github.loupgarou911xd.camera.core.camera.EngineState
import io.github.loupgarou911xd.camera.core.camera.Facing
import io.github.loupgarou911xd.camera.core.camera.FocusPoint
import io.github.loupgarou911xd.camera.core.camera.focusToSensor
import io.github.loupgarou911xd.camera.core.camera.testLens
import io.github.loupgarou911xd.camera.core.settings.AppSettings
import io.github.loupgarou911xd.camera.core.ui.CameraTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AidsViewTest {
    @get:Rule
    val compose = createComposeRule()

    private val back = testLens()
    private val front = testLens(facing = Facing.FRONT).copy(sensorOrientation = 270)
    private var displayDegrees by mutableStateOf(0)
    private var fontScale by mutableStateOf(1f)
    private var state by mutableStateOf(
        CaptureUiState(engine = EngineState.Previewing, mode = CaptureMode.PHOTO, lens = back),
    )
    private val actions = object : AidActions {
        val chosen = mutableListOf<String>()

        @Volatile var gravity: Gravity? = null

        override fun onGravity(gravity: Gravity?) { this.gravity = gravity }
        override fun onHistogram(on: Boolean) { chosen += "histogram $on" }
        override fun onPeaking(on: Boolean) { chosen += "peaking $on" }
        override fun onZebra(on: Boolean) { chosen += "zebra $on" }
    }

    @Before
    fun setUp() = compose.setContent {
        CameraTheme {
            DeviceConfigurationOverride(DeviceConfigurationOverride.FontScale(fontScale)) {
                AidsEffects(state, actions)
                Column {
                    AidsButton(state, actions)
                    val upright = displayDegrees % 180 == 0
                    Box(
                        Modifier
                            .size(if (upright) 180.dp else 240.dp, if (upright) 240.dp else 180.dp)
                            .testTag("picture")
                            .background(Color.Blue),
                    ) { AidsOverlay(state, displayDegrees, Modifier.matchParentSize()) }
                }
            }
        }
    }

    /** A picture from the sensor with one marked corner. */
    private fun markedCorner(right: Boolean, bottom: Boolean): MarkedPicture {
        val pixels = IntArray(64 * 48) { at ->
            val across = if (right) at % 64 >= 56 else at % 64 < 8
            val down = if (bottom) at / 64 >= 40 else at / 64 < 8
            if (across && down) MARK else 0
        }
        return MarkedPicture(64, 48, pixels)
    }

    @Test
    fun aMarkInEachCornerLandsOnTheSamePlaceOfThePreview() {
        for (lens in listOf(back, front)) for (degrees in listOf(0, 90, 180, 270)) {
            for (right in listOf(false, true)) for (bottom in listOf(false, true)) {
                displayDegrees = degrees
                state = state.copy(lens = lens, aids = AidState(marks = markedCorner(right, bottom)))
                compose.waitForIdle()
                val picture = compose.onNodeWithTag("picture").captureToImage().toPixelMap()
                val places = listOf(0.04f, 0.96f).flatMap { x -> listOf(0.04f, 0.96f).map { y -> FocusPoint(x, y) } }
                val marked = places.filter {
                    picture[(it.x * picture.width).toInt(), (it.y * picture.height).toInt()].red > 0.5f
                }
                // Tapping a place focuses on the sensor there, so both must agree about where that is.
                val expected = places.filter {
                    val natural = toNaturalPosition(it, degrees)
                    val sensor = focusToSensor(natural, lens.sensorOrientation, mirrored = lens.facing == Facing.FRONT)
                    (sensor.x > 0.5f) == right && (sensor.y > 0.5f) == bottom
                }
                assertEquals("${lens.facing} $degrees right=$right bottom=$bottom", expected, marked)
                assertEquals(1, marked.size)
            }
        }
    }

    @Test
    fun menuEntriesCarryTheirState() {
        state = state.copy(settings = AppSettings(zebra = true))
        compose.onNodeWithContentDescription("Live aids: zebra").performClick()
        compose.onNodeWithText("Histogram").assertIsOff().performClick()
        compose.onNodeWithText("Focus peaking").assertIsOff().performClick()
        compose.onNodeWithText("Zebra").assertIsOn().performClick()
        assertEquals(listOf("histogram true", "peaking true", "zebra false"), actions.chosen)

        state = state.copy(settings = AppSettings(histogram = true))
        compose.onNodeWithText("Histogram").assertIsOn()
        compose.onNodeWithText("Zebra").assertIsOff()
        val minimum = with(compose.density) { 48.dp.toPx() } - 1
        for (entry in compose.onAllNodes(isToggleable()).fetchSemanticsNodes()) {
            assertTrue("${entry.size}", entry.size.width >= minimum && entry.size.height >= minimum)
        }
    }

    @Test
    fun missingLiveFramesAreExplained() {
        state = state.copy(settings = AppSettings(histogram = true), aids = AidState(unavailable = true))
        compose.onNodeWithContentDescription("Live aids: not available").performClick()
        compose.onNodeWithText("cannot show live aids", substring = true).assertIsDisplayed()
        // It must still be possible to turn them off.
        compose.onNodeWithText("Histogram").assertIsOn().performClick()
        assertEquals(listOf("histogram false"), actions.chosen)
        compose.onNodeWithContentDescription("Histogram of the picture").assertDoesNotExist()
    }

    @Test
    fun peakingIsNotOfferedOnFixedFocus() {
        state = state.copy(lens = back.copy(closestFocusDioptres = 0f), settings = AppSettings(peaking = true))
        compose.onNodeWithContentDescription("Live aids: off").performClick()
        compose.onNodeWithText("Histogram").assertExists()
        compose.onNodeWithText("Focus peaking").assertDoesNotExist()
    }

    @Test
    fun nothingOldIsShownWhileThePreviewPauses() {
        val shown = state.copy(aids = AidState(histogram = IntArray(64) { 1 }))
        state = shown
        compose.onNodeWithContentDescription("Histogram of the picture").assertExists()
        state = shown.copy(series = SeriesState(isRunning = true, trail = TrailProgress(0, 0, null)))
        compose.onNodeWithContentDescription("Histogram of the picture").assertDoesNotExist()
    }

    @Test
    fun aidsCannotChangeDuringASeries() {
        state = state.copy(series = SeriesState(isRunning = true))
        compose.onNodeWithContentDescription("Live aids: off").assertIsNotEnabled()
    }

    @Test
    fun entriesCanBeReachedWithTheLargestText() {
        fontScale = 2f
        state = state.copy(settings = AppSettings(histogram = true), aids = AidState(unavailable = true))
        compose.onNodeWithContentDescription("Live aids: not available").performClick()
        for (name in listOf("Histogram", "Focus peaking", "Zebra")) {
            compose.onNodeWithText(name).performScrollTo().assertIsDisplayed()
        }
    }

    @Test
    fun histogramKeepsAwayFromTheControls() {
        state = state.copy(aids = AidState(histogram = IntArray(64) { it }))
        fun place(degrees: Int): Offset {
            displayDegrees = degrees
            compose.waitForIdle()
            val picture = compose.onNodeWithTag("picture").fetchSemanticsNode().boundsInRoot
            val drawn = compose.onNodeWithContentDescription("Histogram of the picture").fetchSemanticsNode().boundsInRoot
            return Offset((drawn.center.x - picture.left) / picture.width, (drawn.center.y - picture.top) / picture.height)
        }
        assertTrue(place(0).let { it.x < 0.5f && it.y < 0.5f })
        val left = place(90)
        val right = place(270)
        assertTrue("$left", left.x < 0.5f && left.y > 0.5f)
        // The same place on the phone.
        assertEquals(1 - left.x, right.x, 0.02f)
        assertEquals(1 - left.y, right.y, 0.02f)
    }

    @Test
    fun theSensorRunsOnlyForStraightening() {
        compose.waitForIdle()
        assertNull(actions.gravity)
        state = state.copy(settings = AppSettings(autoLevel = true))
        compose.waitUntil(5_000) { actions.gravity != null }

        state = state.copy(mode = CaptureMode.VIDEO)
        compose.waitForIdle()
        assertNull(actions.gravity)
    }

    private companion object {
        const val MARK = 0xFFFF0000.toInt()
    }
}
