// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.feature.capture

import android.graphics.Bitmap
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.DeviceConfigurationOverride
import androidx.compose.ui.test.FontScale
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.loupgarou911xd.camera.core.camera.CaptureControls
import io.github.loupgarou911xd.camera.core.camera.CaptureMode
import io.github.loupgarou911xd.camera.core.camera.ManualControls
import io.github.loupgarou911xd.camera.core.camera.ManualExposure
import io.github.loupgarou911xd.camera.core.camera.testLens
import io.github.loupgarou911xd.camera.core.settings.AppSettings
import io.github.loupgarou911xd.camera.core.settings.RawChoice
import io.github.loupgarou911xd.camera.core.settings.SeriesKind
import io.github.loupgarou911xd.camera.core.ui.CameraTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class StarTrailsPanelTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private var fontScale by mutableStateOf(1f)
    private var state by mutableStateOf(
        CaptureUiState(
            mode = CaptureMode.PRO,
            lens = testLens(),
            controls = CaptureControls(manual = ManualControls(ManualExposure(400, 30_000_000_000), 0f)),
            settings = AppSettings(series = SeriesKind.STAR_TRAILS),
        ),
    )
    private val answers = mutableListOf<Boolean>()
    private val leftovers = mutableListOf<Boolean>()

    private val actions = object : SeriesActions {
        override fun onSetup(change: (AppSettings) -> AppSettings) {
            state = state.copy(settings = change(state.settings))
        }

        override fun onAnswer(start: Boolean) { answers += start }
        override fun onLeftover(save: Boolean) { leftovers += save }
    }

    private val running = SeriesState(isRunning = true, trail = TrailProgress(shots = 12, seconds = 365, totalSeconds = 1_800))

    @Before
    fun setUp() = compose.setContent {
        CameraTheme {
            DeviceConfigurationOverride(DeviceConfigurationOverride.FontScale(fontScale)) {
                SeriesEffects(state, actions)
                Column { SeriesPanel(state, actions) }
            }
        }
    }

    @Test
    fun theSetupSaysWhatASeriesTakes() {
        compose.onNodeWithText("Star trails: 30 minutes").performClick()
        compose.onNodeWithText("Each shot takes 30 s.", substring = true).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("tripod", substring = true).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("15 minutes").performScrollTo().performClick()
        compose.onNodeWithText("Keep the separate shots").performScrollTo().performClick()
        compose.onNodeWithText("30 shots need about 180 MB.").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Until stopped").performScrollTo().performClick()
        compose.onNodeWithText("120 shots need about 720 MB every hour.").performScrollTo().assertIsDisplayed()
        assertEquals(AppSettings(series = SeriesKind.STAR_TRAILS, trailMinutes = 0, keepTrailShots = true), state.settings)
        compose.onNodeWithText("Keep the separate shots").assertIsOn()
    }

    @Test
    fun rawAloneIsExplainedBeforehand() {
        state = state.copy(settings = state.settings.copy(raw = RawChoice.ONLY))
        compose.onNodeWithText("Star trails: 30 minutes").performClick()
        compose.onNodeWithText("Star trails cannot be made from RAW files alone.", substring = true)
            .performScrollTo().assertIsDisplayed()
    }

    @Test
    fun theSetupFitsWithTheLargestText() {
        fontScale = 2f
        compose.onNodeWithText("Star trails: 30 minutes").performClick()
        for (name in listOf("Star trails", "1 hour", "Keep the separate shots")) {
            compose.onNodeWithText(name).performScrollTo().assertIsDisplayed()
        }
        compose.onNodeWithText("Close").assertIsDisplayed()
    }

    @Test
    fun progressShowsThePictureTheTimeAndTheShots() {
        val picture = Bitmap.createBitmap(400, 300, Bitmap.Config.ARGB_8888)
        state = state.copy(series = running.copy(trail = running.trail!!.copy(picture = picture)))
        compose.onNodeWithContentDescription("Star trails so far").assertIsDisplayed()
        compose.onNodeWithText("Shots: 12").assertIsDisplayed()
        compose.onNodeWithText("06:05 of 30:00").assertIsDisplayed()
        state = state.copy(series = running.copy(trail = running.trail!!.copy(totalSeconds = null)))
        compose.onNodeWithText("06:05").assertIsDisplayed()
        state = state.copy(series = running.copy(isStopping = true))
        compose.onNodeWithText("Saving the picture").assertIsDisplayed()
    }

    @Test
    fun warningsHaveToBeAccepted() {
        state = state.copy(series = SeriesState(isRunning = true, question = TrailWarning.entries))
        compose.onNodeWithText("Your phone is hot", substring = true).assertIsDisplayed()
        compose.onNodeWithText("The battery is low", substring = true).assertIsDisplayed()
        compose.onNodeWithText("may not have enough space", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Start anyway").performClick()
        compose.onNodeWithText("Cancel").performClick()
        assertEquals(listOf(true, false), answers)
    }

    @Test
    fun aLeftoverIsOfferedOnlyToTheOwnerInTheOwnCamera() {
        state = state.copy(mode = CaptureMode.PHOTO, series = SeriesState(hasLeftover = true))
        compose.onNodeWithText("Save").performClick()
        compose.onNodeWithText("Discard").performClick()
        assertEquals(listOf(true, false), leftovers)

        state = state.copy(isLocked = true)
        compose.onNodeWithText("Discard").assertDoesNotExist()
        state = state.copy(isLocked = false, canChangeMode = false)
        compose.onNodeWithText("Discard").assertDoesNotExist()
    }

    private fun brightness() = compose.runOnIdle { compose.activity.window.attributes.screenBrightness }

    @Test
    fun theScreenDimsAndATouchBrightensIt() {
        val normal = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
        compose.mainClock.autoAdvance = false
        state = state.copy(series = running)
        compose.mainClock.advanceTimeBy(9_000)
        assertEquals(normal, brightness())
        // Progress must not keep the screen bright.
        state = state.copy(series = running.copy(trail = running.trail!!.copy(shots = 13)))
        compose.mainClock.advanceTimeBy(1_500)
        assertTrue("${brightness()}", brightness() in 0.001f..0.05f)

        compose.onNodeWithContentDescription("Brighten the screen").performClick()
        compose.mainClock.advanceTimeBy(500)
        assertEquals(normal, brightness())
        compose.mainClock.advanceTimeBy(10_500)
        assertTrue(brightness() > 0)

        state = state.copy(series = SeriesState())
        compose.mainClock.advanceTimeBy(500)
        assertEquals(normal, brightness())
    }
}
