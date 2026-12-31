// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.feature.capture

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.DeviceConfigurationOverride
import androidx.compose.ui.test.FontScale
import androidx.compose.ui.test.ForcedSize
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.test.then
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.loupgarou911xd.camera.core.camera.CameraReadings
import io.github.loupgarou911xd.camera.core.camera.CaptureControls
import io.github.loupgarou911xd.camera.core.camera.CaptureMode
import io.github.loupgarou911xd.camera.core.camera.EngineState
import io.github.loupgarou911xd.camera.core.camera.FlashMode
import io.github.loupgarou911xd.camera.core.camera.FocusPoint
import io.github.loupgarou911xd.camera.core.camera.LensChoice
import io.github.loupgarou911xd.camera.core.camera.ManualControls
import io.github.loupgarou911xd.camera.core.camera.ManualExposure
import io.github.loupgarou911xd.camera.core.camera.WhiteBalance
import io.github.loupgarou911xd.camera.core.camera.testLens
import io.github.loupgarou911xd.camera.core.settings.AppSettings
import io.github.loupgarou911xd.camera.core.settings.PixelSize
import io.github.loupgarou911xd.camera.core.settings.PrivacyLevel
import io.github.loupgarou911xd.camera.core.settings.RawChoice
import io.github.loupgarou911xd.camera.core.ui.CameraTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ProPanelTest {
    @get:Rule
    val compose = createComposeRule()

    private val lens = testLens()
    private val pro = RecordedPro()
    private var fontScale by mutableStateOf(1f)
    private var forced by mutableStateOf<DpSize?>(null)
    private var displayDegrees by mutableStateOf(0)
    private var state by mutableStateOf(
        CaptureUiState(
            engine = EngineState.Previewing,
            previewSize = PixelSize(1440, 1080),
            mode = CaptureMode.PRO,
            canScan = true,
            canRecord = true,
            canUsePro = true,
            lens = lens,
            choices = listOf(LensChoice(lens, 1f, "1x")),
            canFlip = true,
            shutterEnabled = true,
            pro = ProState(open = true, tab = ProTab.ISO),
        ),
    )

    @Before
    fun setUp() = compose.setContent {
        CameraTheme {
            val text = DeviceConfigurationOverride.FontScale(fontScale)
            val size = forced?.let { DeviceConfigurationOverride.ForcedSize(it) }
            DeviceConfigurationOverride(if (size == null) text else size then text) {
                CaptureContent(
                    state = state,
                    actions = Actions(pro),
                    onOpenSettings = {},
                    onOpenLastShot = {},
                    displayDegrees = displayDegrees,
                    preview = { modifier -> Box(modifier) },
                )
            }
        }
    }

    private fun show(tab: ProTab, controls: CaptureControls = CaptureControls()) {
        state = state.copy(pro = state.pro.copy(tab = tab), controls = controls)
        compose.waitForIdle()
    }

    private fun manual(manual: ManualControls) = CaptureControls(manual = manual)

    @Test
    fun aButtonOpensAndClosesThePanel() {
        compose.onNodeWithContentDescription("Close manual controls").performClick()
        state = state.copy(pro = ProState())
        compose.onNodeWithTag("pro panel").assertDoesNotExist()
        compose.onNodeWithContentDescription("Manual controls").performClick()
        assertEquals(listOf(false, true), pro.open)
    }

    @Test
    fun theClosedPanelStillShowsTheManualExposure() {
        state = state.copy(pro = ProState(), controls = manual(ManualControls(ManualExposure(400, 2_000_000_000))))
        compose.onNodeWithContentDescription("Manual controls, ISO 400, 2 s").assertExists()
        compose.onNodeWithText("ISO 400, 2 s").assertExists()
    }

    @Test
    fun draggingDownClosesThePanel() {
        compose.onNodeWithTag("pro panel").performTouchInput { swipeDown() }
        assertEquals(listOf(false), pro.open)
    }

    @Test
    fun plusAndMinusChangeOneStep() {
        show(ProTab.ISO, manual(ManualControls(ManualExposure(200, 1_000_000))))
        compose.onNodeWithContentDescription("More, ISO 200").performClick()
        compose.onNodeWithContentDescription("Less, ISO 200").performClick()
        assertEquals(listOf(1, -1), pro.steps)
    }

    @Test
    fun theSliderMovesTheDial() {
        show(ProTab.ISO, manual(ManualControls(ManualExposure(200, 1_000_000))))
        compose.onNode(hasContentDescription("ISO 200") and !hasClickAction())
            .performSemanticsAction(SemanticsActions.SetProgress) { it(0.5f) }
        assertEquals(0.5f, pro.slides.single(), 0.01f)
    }

    @Test
    fun labelsIncludeTheValue() {
        val manual = ManualControls(ManualExposure(200, 2_000_000_000), focusDioptres = 5f, WhiteBalance.Temperature(4_000))
        val expected = mapOf(
            ProTab.ISO to "ISO 200",
            ProTab.SHUTTER to "Shutter 2 s",
            ProTab.FOCUS to "Focus: 50% of the way to far",
            ProTab.WHITE_BALANCE to "4000 K",
        )
        state = state.copy(pro = state.pro.copy(focusPosition = 0.5f))
        for ((tab, value) in expected) {
            show(tab, manual(manual))
            compose.onNodeWithContentDescription("More, $value").assertExists()
            compose.onNodeWithContentDescription("Less, $value").assertExists()
            compose.onNode(hasContentDescription(value) and !hasClickAction()).assertExists()
        }
        show(ProTab.BRIGHTNESS, CaptureControls(evIndex = 6))
        compose.onNodeWithContentDescription("More, Brightness +1.0").assertExists()
    }

    @Test
    fun automaticValuesShowWhatTheCameraUses() {
        state = state.copy(readings = CameraReadings(320, 10_000_000, null))
        show(ProTab.ISO)
        compose.onNodeWithText("ISO 320, auto").assertExists()
        compose.onNodeWithText("Auto").assertIsSelected()
        show(ProTab.SHUTTER)
        compose.onNodeWithText("Shutter 1/100, auto").assertExists()
        show(ProTab.SHUTTER, manual(ManualControls(ManualExposure(200, 1_000_000))))
        compose.onNodeWithText("Auto").performClick()
        assertEquals(1, pro.auto)
    }

    @Test
    fun onlyTabsThatApplyAreShown() {
        state = state.copy(pro = state.pro.copy(tabs = listOf(ProTab.ISO, ProTab.SHUTTER)))
        compose.onNodeWithText("Shutter").performClick()
        assertEquals(listOf(ProTab.SHUTTER), pro.tabs)
        compose.onNodeWithText("Focus").assertDoesNotExist()
        compose.onNodeWithText("Brightness").assertDoesNotExist()
    }

    @Test
    fun whiteBalanceOffersWhatTheLensHas() {
        state = state.copy(lens = lens.copy(awbModes = listOf(5, 99), canSetTemperature = false))
        show(ProTab.WHITE_BALANCE)
        compose.onNodeWithText("Auto").assertIsSelected()
        compose.onNodeWithText("Daylight").performScrollTo().performClick()
        compose.onNodeWithText("Lock").performScrollTo().performClick()
        assertEquals(listOf(WhiteBalance.Preset(5), WhiteBalance.Locked), pro.balances)
        compose.onNodeWithText("Cloudy").assertDoesNotExist()
        compose.onNodeWithText("5500 K").assertDoesNotExist()
        compose.onNodeWithTag("dial").assertDoesNotExist()
    }

    @Test
    fun everyControlHasALabelAndIsLargeEnough() {
        val minimum = with(compose.density) { 48.dp.toPx() } - 1
        for (tab in ProTab.entries) {
            show(tab)
            val nodes = compose.onAllNodes(hasClickAction() and hasAnyAncestor(hasTestTag("pro panel"))).fetchSemanticsNodes()
            assertTrue("$tab has only ${nodes.size}", nodes.size >= 12)
            for (node in nodes) {
                val labels = node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() +
                    node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text }
                assertTrue("No label on $node", labels.any { it.isNotBlank() })
                assertTrue("$labels is ${node.size}", node.size.width >= minimum && node.size.height >= minimum)
            }
        }
    }

    @Test
    fun thePanelCoversNeitherTheShutterNorTheModes() {
        fontScale = 2f
        state = state.copy(settings = explained)
        val setups = listOf(null to 0, DpSize(320.dp, 520.dp) to 0, DpSize(640.dp, 320.dp) to 90, DpSize(640.dp, 320.dp) to 270)
        for ((size, degrees) in setups) {
            forced = size
            displayDegrees = degrees
            for (tab in ProTab.entries) {
                show(tab, CaptureControls(zoom = 2f))
                val where = "$tab at $size, $degrees"
                val panel = compose.onNodeWithTag("pro panel").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
                val shutter = compose.onNodeWithContentDescription("Take photo").assertIsDisplayed().fetchSemanticsNode()
                // It is round, so it has lost height if it is wider than it is high.
                assertEquals("Shutter for $where", shutter.boundsInRoot.width, shutter.boundsInRoot.height, 2f)
                assertFalse("Shutter for $where", panel.overlaps(shutter.boundsInRoot))
                for (mode in listOf("Scan", "Photo", "Pro", "Video")) {
                    val name = compose.onNode(hasText(mode) and hasClickAction()).fetchSemanticsNode()
                    val visible: Rect = name.boundsInRoot
                    assertFalse("$mode for $where", !visible.isEmpty && panel.overlaps(visible))
                }
                val settings = compose.onNodeWithContentDescription("Settings").fetchSemanticsNode().boundsInRoot
                assertFalse("Settings for $where", panel.overlaps(settings))
            }
        }
    }

    @Test
    fun everyValueCanBeReachedWithTheLargestText() {
        fontScale = 2f
        state = state.copy(settings = AppSettings(raw = RawChoice.ONLY, rawExplained = true))
        for (size in listOf(DpSize(320.dp, 520.dp), DpSize(640.dp, 320.dp))) {
            forced = size
            show(ProTab.ISO, manual(ManualControls(ManualExposure(200, 1_000_000))))
            // The panel opens at its top, whatever is chosen further down.
            compose.onNodeWithContentDescription("Close manual controls").assertIsDisplayed()
            compose.onNodeWithText("White balance").performScrollTo().assertIsDisplayed()
            compose.onNodeWithContentDescription("More, ISO 200").performScrollTo().assertIsDisplayed().performClick()
            // Scrolling to a choice moves only its own row.
            compose.onNodeWithTag("pro panel").performTouchInput { swipeUp() }
            compose.onNodeWithText("RAW only").performScrollTo().assertIsDisplayed()
            compose.onNodeWithContentDescription("Close manual controls").performScrollTo()
        }
        assertEquals(listOf(1, 1), pro.steps)
    }

    private val explained = AppSettings(raw = RawChoice.WITH_PHOTO, rawExplained = true)

    @Test
    fun rawIsChosenInThePanel() {
        compose.onNodeWithText("Photo only").performScrollTo().assertIsSelected()
        compose.onNodeWithText("RAW and photo").performScrollTo().performClick()
        compose.onNodeWithText("RAW only").performScrollTo().performClick()
        assertEquals(listOf(RawChoice.WITH_PHOTO, RawChoice.ONLY), pro.raws)
    }

    @Test
    fun onlyTheOwnerIsToldWhatRawGivesAway() {
        val unexplained = state.copy(settings = AppSettings(raw = RawChoice.ONLY))
        state = unexplained.copy(isLocked = true)
        compose.onNodeWithText("sensor data", substring = true).assertDoesNotExist()
        state = unexplained
        compose.onNodeWithText("sensor data", substring = true).assertExists()
    }

    @Test
    fun rawIsHiddenWithoutIt() {
        state = state.copy(lens = lens.copy(rawSize = null), settings = AppSettings(raw = RawChoice.ONLY))
        compose.onNodeWithText("RAW only").assertDoesNotExist()
        compose.onNodeWithText("can reveal", substring = true).assertDoesNotExist()
    }

    @Test
    fun rawCannotChangeDuringALongExposure() {
        state = state.copy(exposingNs = 30_000_000_000, settings = explained)
        compose.onNodeWithText("RAW only").assertIsNotEnabled()
    }

    @Test
    fun theFirstRawExplainsWhatItGivesAway() {
        compose.onNodeWithText("can reveal", substring = true).assertDoesNotExist()
        state = state.copy(settings = AppSettings(raw = RawChoice.WITH_PHOTO))
        compose.onNodeWithText("can reveal", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Close").performClick()
        assertEquals(1, pro.explained)
        state = state.copy(settings = explained)
        compose.onNodeWithText("can reveal", substring = true).assertDoesNotExist()
        // It would not be true for files that keep their details.
        state = state.copy(settings = AppSettings(raw = RawChoice.WITH_PHOTO, privacy = PrivacyLevel.STANDARD))
        compose.onNodeWithText("can reveal", substring = true).assertDoesNotExist()
    }

    @Test
    fun zoomingSaysThatRawIsNotCropped() {
        for (open in listOf(true, false)) {
            state = state.copy(pro = ProState(open), settings = explained, controls = CaptureControls(zoom = 1f))
            compose.onNodeWithText("without zoom", substring = true).assertDoesNotExist()
            state = state.copy(controls = CaptureControls(zoom = 2f))
            compose.onNodeWithText("without zoom", substring = true).assertExists()
            state = state.copy(settings = AppSettings())
            compose.onNodeWithText("without zoom", substring = true).assertDoesNotExist()
        }
    }

    @Test
    fun aMissingHalfIsNamed() {
        state = state.copy(message = CaptureMessage.RawMissing)
        compose.onNodeWithText("Only the photo was saved. The RAW file is missing.").assertExists()
    }

    @Test
    fun aRunningSeriesHidesThePanel() {
        state = state.copy(series = SeriesState(isRunning = true))
        compose.onNodeWithTag("pro panel").assertDoesNotExist()
        compose.onNodeWithContentDescription("Manual controls").assertDoesNotExist()
    }

    private class RecordedPro : ProActions {
        val open = mutableListOf<Boolean>()
        val tabs = mutableListOf<ProTab>()
        val steps = mutableListOf<Int>()
        val slides = mutableListOf<Float>()
        val balances = mutableListOf<WhiteBalance>()
        val raws = mutableListOf<RawChoice>()
        var explained = 0
        var auto = 0

        override fun onOpen(open: Boolean) { this.open += open }
        override fun onTab(tab: ProTab) { tabs += tab }
        override fun onStep(steps: Int) { this.steps += steps }
        override fun onSlide(position: Float) { slides += position }
        override fun onWhiteBalance(balance: WhiteBalance) { balances += balance }
        override fun onAuto() { auto++ }
        override fun onRaw(choice: RawChoice) { raws += choice }
        override fun onRawExplained() { explained++ }
    }

    private class Actions(override val pro: ProActions) : CaptureActions {
        override val aids = object : AidActions {}
        override val series = object : SeriesActions {}
        override val merge = object : MergeActions {}
        override val panorama = object : PanoramaActions {}

        override fun onShutter() = Unit
        override fun onPause() = Unit
        override fun onMode(mode: CaptureMode) = Unit
        override fun onZoom(zoom: Float) = Unit
        override fun onLens(choice: LensChoice) = Unit
        override fun onFlipCamera() = Unit
        override fun onFocus(point: FocusPoint) = Unit
        override fun onExposure(evIndex: Int) = Unit
        override fun onFlash(mode: FlashMode) = Unit
        override fun onTimer(seconds: Int) = Unit
        override fun onPrivacy(level: PrivacyLevel) = Unit
        override fun onRetry() = Unit
        override fun onSaveAsIs() = Unit
        override fun onMessageShown() = Unit
        override fun onDoNotSave() = Unit
    }
}
