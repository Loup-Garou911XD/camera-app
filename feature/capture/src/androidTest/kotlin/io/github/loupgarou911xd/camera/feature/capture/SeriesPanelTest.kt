// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.feature.capture

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.DeviceConfigurationOverride
import androidx.compose.ui.test.FontScale
import androidx.compose.ui.test.ForcedSize
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.then
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.loupgarou911xd.camera.core.camera.CameraReadings
import io.github.loupgarou911xd.camera.core.camera.CaptureMode
import io.github.loupgarou911xd.camera.core.camera.EngineState
import io.github.loupgarou911xd.camera.core.camera.LensChoice
import io.github.loupgarou911xd.camera.core.camera.testLens
import io.github.loupgarou911xd.camera.core.settings.AppSettings
import io.github.loupgarou911xd.camera.core.settings.ExposureStep
import io.github.loupgarou911xd.camera.core.settings.PixelSize
import io.github.loupgarou911xd.camera.core.settings.SeriesKind
import io.github.loupgarou911xd.camera.core.ui.CameraTheme
import java.lang.reflect.Proxy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SeriesPanelTest {
    @get:Rule
    val compose = createComposeRule()

    private val lens = testLens()
    private var near = 0
    private var far = 0
    private var fontScale by mutableStateOf(1f)
    private var landscape by mutableStateOf(false)
    private var displayDegrees by mutableStateOf(0)

    /** Smaller than the screen's own where a larger screen is imitated. */
    private var density = Density(1f)
    private var state by mutableStateOf(
        CaptureUiState(
            engine = EngineState.Previewing,
            previewSize = PixelSize(1440, 1080),
            mode = CaptureMode.PRO,
            canUsePro = true,
            canRecord = true,
            canScan = true,
            lens = lens,
            choices = listOf(LensChoice(lens, 1f, "1x")),
            shutterEnabled = true,
            readings = CameraReadings(iso = 100, shutterNs = 10_000_000, focusDioptres = 2f),
        ),
    )

    private val series = object : SeriesActions {
        override fun onSetup(change: (AppSettings) -> AppSettings) {
            state = state.copy(settings = change(state.settings))
        }

        override fun onNear() { near++ }
        override fun onFar() { far++ }
    }

    private val unused = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(CaptureActions::class.java)) { _, method, _ ->
        error("${method.name} was not expected")
    } as CaptureActions

    private val actions = object : CaptureActions by unused {
        override val pro = object : ProActions {}
        override val aids = object : AidActions {}
        override val series = this@SeriesPanelTest.series
        override val night = object : NightActions {}
        override fun onMessageShown() = Unit
    }

    @Before
    fun setUp() = compose.setContent {
        CameraTheme {
            val text = DeviceConfigurationOverride.FontScale(fontScale)
            val size = DeviceConfigurationOverride.ForcedSize(DpSize(640.dp, 320.dp))
            DeviceConfigurationOverride(if (landscape) size then text else text) {
                density = LocalDensity.current
                CaptureContent(state, actions, {}, {}, displayDegrees) { modifier -> Box(modifier) }
            }
        }
    }

    @Test
    fun bracketingIsSetUpInOnePlace() {
        compose.onNodeWithText("Series: off").performClick()
        compose.onNodeWithText("Exposure bracketing").performScrollTo().performClick()
        compose.onNodeWithText("5 photos").performScrollTo().performClick()
        compose.onNodeWithText("2 stops").performScrollTo().performClick().assertIsSelected()
        assertEquals(
            AppSettings(series = SeriesKind.EXPOSURE, exposureShots = 5, exposureStep = ExposureStep.TWO),
            state.settings,
        )
        compose.onNodeWithText("Focus bracketing").performScrollTo().performClick()
        compose.onNodeWithText("0% is far away, 100% is as close", substring = true).assertExists()
        compose.onNodeWithText("9 photos").performScrollTo().performClick()
        assertEquals(SeriesKind.FOCUS to 9, state.settings.series to state.settings.focusShots)
        compose.onNodeWithText("Close").performClick()
        compose.onNodeWithText("Focus: 9 photos").assertIsDisplayed()
    }

    @Test
    fun theRealNumberOfPhotosIsShown() {
        // At ISO 100, the darkest of the seven would need a quicker shutter than 1/10,000 s.
        state = state.copy(
            settings = AppSettings(series = SeriesKind.EXPOSURE, exposureShots = 7, exposureStep = ExposureStep.TWO),
            readings = CameraReadings(iso = 100, shutterNs = 1_600_000, focusDioptres = 2f),
        )
        compose.onNodeWithText("Exposure: 6 photos").performClick()
        compose.onNodeWithText("This lens can take 6 of these 7 photos.").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun focusPointsAreSetFromTheScreen() {
        state = state.copy(settings = AppSettings(series = SeriesKind.FOCUS), series = SeriesState(near = 8f, far = 0f))
        compose.onNodeWithText("Set near point (80%)").performClick()
        compose.onNodeWithText("Set far point (0%)").performClick()
        assertEquals(1 to 1, near to far)
    }

    @Test
    fun onlyWhatTheLensCanDoIsOffered() {
        state = state.copy(lens = lens.copy(closestFocusDioptres = 0f), settings = AppSettings(series = SeriesKind.FOCUS))
        compose.onNodeWithText("Series: off").performClick()
        compose.onNodeWithText("Exposure bracketing").assertExists()
        compose.onNodeWithText("Focus bracketing").assertDoesNotExist()
    }

    @Test
    fun aRunningSeriesShowsItsProgress() {
        state = state.copy(series = SeriesState(isRunning = true, progress = SeriesProgress(done = 1, total = 5)))
        compose.onNodeWithText("Photo 2 of 5").assertIsDisplayed()
        compose.onNodeWithText("Series: off").assertDoesNotExist()
        state = state.copy(series = state.series.copy(isStopping = true))
        compose.onNodeWithText("Finishing this photo").assertIsDisplayed()
    }

    @Test
    fun everythingFitsWithTheLargestText() {
        fontScale = 2f
        state = state.copy(settings = AppSettings(series = SeriesKind.FOCUS))
        for ((wide, degrees) in listOf(false to 0, true to 90, true to 270)) {
            landscape = wide
            displayDegrees = degrees
            assertLargeEnough(listOf("Focus: 5 photos", "Set near point (100%)", "Set far point (0%)"))
        }
        landscape = false
        compose.onNodeWithText("Focus: 5 photos").performClick()
        for (name in listOf("Off", "Exposure bracketing", "Focus bracketing", "10 photos", "Close")) {
            val node = compose.onNodeWithText(name)
            if (name != "Close") node.performScrollTo()
            node.assertIsDisplayed()
        }
    }

    private fun assertLargeEnough(names: List<String>) {
        compose.waitForIdle()
        val minimum = with(density) { 48.dp.toPx() } - 1
        for (name in names) {
            compose.onNodeWithText(name).assertIsDisplayed()
            val node = compose.onAllNodes(hasClickAction()).fetchSemanticsNodes()
                .single { it.config.getOrNull(SemanticsProperties.Text).orEmpty().any { text -> text.text == name } }
            val bounds = node.touchBoundsInRoot
            assertTrue("$name is ${bounds.size}", bounds.width >= minimum && bounds.height >= minimum)
        }
    }
}
