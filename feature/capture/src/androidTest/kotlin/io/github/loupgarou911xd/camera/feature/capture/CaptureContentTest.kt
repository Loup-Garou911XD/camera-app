// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.feature.capture

import android.view.KeyEvent as NativeKeyEvent
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.DeviceConfigurationOverride
import androidx.compose.ui.test.FontScale
import androidx.compose.ui.test.ForcedSize
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyPress
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pinch
import androidx.compose.ui.test.swipe
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.test.then
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.loupgarou911xd.camera.core.camera.CaptureControls
import io.github.loupgarou911xd.camera.core.camera.CaptureMode
import io.github.loupgarou911xd.camera.core.camera.EngineState
import io.github.loupgarou911xd.camera.core.camera.FailureReason
import io.github.loupgarou911xd.camera.core.camera.FlashMode
import io.github.loupgarou911xd.camera.core.camera.FocusPoint
import io.github.loupgarou911xd.camera.core.camera.LensChoice
import io.github.loupgarou911xd.camera.core.camera.ManualControls
import io.github.loupgarou911xd.camera.core.camera.ManualExposure
import io.github.loupgarou911xd.camera.core.camera.testLens
import io.github.loupgarou911xd.camera.core.settings.AppSettings
import io.github.loupgarou911xd.camera.core.settings.PixelSize
import io.github.loupgarou911xd.camera.core.settings.PrivacyLevel
import io.github.loupgarou911xd.camera.core.settings.RawChoice
import io.github.loupgarou911xd.camera.core.settings.SeriesKind
import io.github.loupgarou911xd.camera.core.settings.VolumeKeyAction
import io.github.loupgarou911xd.camera.core.ui.CameraTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CaptureContentTest {
    @get:Rule
    val compose = createComposeRule()

    private val lens = testLens()
    private val actions = RecordedActions()
    private var openedSettings = 0
    private var fontScale by mutableStateOf(1f)
    private var landscape by mutableStateOf(false)
    private var displayDegrees by mutableStateOf(0)
    private var state by mutableStateOf(
        CaptureUiState(
            engine = EngineState.Previewing,
            previewSize = PixelSize(1440, 1080),
            lens = lens,
            choices = listOf(LensChoice(lens, 1f, "1x"), LensChoice(testLens(id = "2"), 1f, "2x")),
            canFlip = true,
            shutterEnabled = true,
        ),
    )

    @Before
    fun setUp() = compose.setContent {
        CameraTheme {
            val text = DeviceConfigurationOverride.FontScale(fontScale)
            // Drawn smaller where the screen is not wide enough, so that nothing lies outside it.
            val size = DeviceConfigurationOverride.ForcedSize(DpSize(640.dp, 320.dp))
            DeviceConfigurationOverride(if (landscape) size then text else text) {
                CaptureContent(
                    state = state,
                    actions = actions,
                    onOpenSettings = { openedSettings++ },
                    onOpenLastShot = {},
                    displayDegrees = displayDegrees,
                    preview = { modifier -> Box(modifier) },
                )
            }
        }
    }

    @Test
    fun everyControlHasALabelAndIsLargeEnough() {
        compose.onNodeWithContentDescription("Adjust zoom and brightness").performClick()
        val minimum = with(compose.density) { 48.dp.toPx() } - 1
        val nodes = compose.onAllNodes(hasClickAction()).fetchSemanticsNodes()
        assertTrue("Found only ${nodes.size} controls", nodes.size >= 9)
        for (node in nodes) {
            val labels = node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() +
                node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text }
            assertTrue("No label on $node", labels.any { it.isNotBlank() })
            val bounds = node.touchBoundsInRoot
            assertTrue("$labels is ${bounds.size}", bounds.width >= minimum && bounds.height >= minimum)
        }
    }

    @Test
    fun shutterWorksThroughItsAccessibilityAction() {
        compose.onNodeWithContentDescription("Take photo").performSemanticsAction(SemanticsActions.OnClick)
        assertEquals(1, actions.shutter)
    }

    @Test
    fun shutterIsOffWhileSavingIsBehind() {
        state = state.copy(shutterEnabled = false)
        compose.onNodeWithContentDescription("Take photo").assertIsNotEnabled()
    }

    @Test
    fun tapFocusesWhereThePictureWasTouched() {
        compose.onNodeWithTag("preview").performTouchInput { click(percentOffset(0.25f, 0.5f)) }
        val point = actions.focus.single()
        assertEquals(0.25f, point.x, 0.02f)
        assertEquals(0.5f, point.y, 0.02f)
    }

    @Test
    fun pinchZoomsIn() {
        compose.onNodeWithTag("preview").performTouchInput {
            pinch(
                percentOffset(0.45f, 0.5f), percentOffset(0.2f, 0.5f),
                percentOffset(0.55f, 0.5f), percentOffset(0.8f, 0.5f),
            )
        }
        assertTrue("${actions.zoom}", actions.zoom.last() > 1f)
        assertTrue(actions.focus.isEmpty())
    }

    @Test
    fun dragUpBrightens() {
        compose.onNodeWithTag("preview").performTouchInput { swipeUp(centerY, height * 0.2f) }
        assertTrue("${actions.exposure}", actions.exposure.last() > 0)
        assertTrue(actions.focus.isEmpty())
    }

    @Test
    fun volumeKeysFollowTheSetting() {
        press(NativeKeyEvent.KEYCODE_VOLUME_UP)
        assertEquals(1, actions.shutter)

        state = state.copy(settings = AppSettings(volumeKeys = VolumeKeyAction.ZOOM), controls = CaptureControls(zoom = 2f))
        compose.waitForIdle()
        press(NativeKeyEvent.KEYCODE_VOLUME_UP)
        press(NativeKeyEvent.KEYCODE_VOLUME_DOWN)
        assertTrue(actions.zoom[0] > 2f && actions.zoom[1] < 2f)

        state = state.copy(settings = AppSettings(volumeKeys = VolumeKeyAction.SYSTEM))
        compose.waitForIdle()
        assertEquals(false, press(NativeKeyEvent.KEYCODE_VOLUME_UP))
        assertEquals(1, actions.shutter)
    }

    private fun press(code: Int): Boolean =
        compose.onRoot().let { root ->
            var used = false
            for (action in listOf(NativeKeyEvent.ACTION_DOWN, NativeKeyEvent.ACTION_UP)) {
                used = root.performKeyPress(KeyEvent(NativeKeyEvent(action, code))) || used
            }
            used
        }

    @Test
    fun flashAndTimerAreChosenFromMenus() {
        compose.onNodeWithContentDescription("Flash: off").performClick()
        compose.onNodeWithText("Auto").performClick()
        assertEquals(listOf(FlashMode.AUTO), actions.flash)

        compose.onNodeWithContentDescription("Timer: off").performClick()
        compose.onNodeWithText("3 seconds").performClick()
        assertEquals(listOf(3), actions.timer)
    }

    @Test
    fun flashIsHiddenWithoutOne() {
        state = state.copy(lens = lens.copy(hasFlash = false))
        compose.onNodeWithContentDescription("Flash: off").assertDoesNotExist()
    }

    @Test
    fun privacyChoiceStatesItsLimits() {
        compose.onNodeWithContentDescription("Privacy: private").performClick()
        compose.onNodeWithText("still show when", substring = true).assertExists()
        compose.onNodeWithText("Standard").performClick()
        assertEquals(listOf(PrivacyLevel.STANDARD), actions.privacy)
    }

    @Test
    fun savingWithDetailsNeedsAnExplicitChoice() {
        state = state.copy(message = CaptureMessage.CannotRemoveDetails)
        compose.onNodeWithText("Don't save").performClick()
        assertEquals(0, actions.savedAsIs)
        assertEquals(1, actions.refused)

        compose.onNodeWithText("Save anyway").performClick()
        assertEquals(1, actions.savedAsIs)
    }

    @Test
    fun failureOffersARetry() {
        state = state.copy(engine = EngineState.Failed(FailureReason.DEVICE_ERROR), shutterEnabled = false)
        compose.onNodeWithText("Try again").performClick()
        assertEquals(1, actions.retry)
    }

    @Test
    fun modeIsChosenByTapOrSwipe() {
        state = state.copy(canRecord = true)
        compose.onNodeWithText("Video").performClick()
        assertEquals(listOf(CaptureMode.VIDEO), actions.mode)

        compose.onNodeWithTag("preview").performTouchInput { swipeLeft() }
        assertEquals(listOf(CaptureMode.VIDEO, CaptureMode.VIDEO), actions.mode)
        state = state.copy(mode = CaptureMode.VIDEO)
        compose.onNodeWithTag("preview").performTouchInput { swipeRight() }
        assertEquals(CaptureMode.PHOTO, actions.mode.last())
        assertTrue(actions.focus.isEmpty() && actions.exposure.isEmpty())
    }

    @Test
    fun swipingMovesOneModeAtATime() {
        state = state.copy(canRecord = true, canScan = true)
        compose.onNodeWithTag("preview").performTouchInput { swipeRight() }
        assertEquals(listOf(CaptureMode.SCAN), actions.mode)

        state = state.copy(mode = CaptureMode.SCAN)
        compose.onNodeWithTag("preview").performTouchInput { swipeRight() }
        assertEquals(1, actions.mode.size)
        compose.onNodeWithTag("preview").performTouchInput { swipeLeft() }
        assertEquals(CaptureMode.PHOTO, actions.mode.last())
    }

    @Test
    fun scanModeExplainsItselfAndHasNoShutter() {
        state = state.copy(canScan = true, mode = CaptureMode.SCAN, shutterEnabled = false)
        compose.onNodeWithText("Point the camera at a code").assertExists()
        compose.onNodeWithContentDescription("Take photo").assertDoesNotExist()
        compose.onNodeWithContentDescription("Timer: off").assertDoesNotExist()
        compose.onNodeWithText("Photo").performClick()
        assertEquals(listOf(CaptureMode.PHOTO), actions.mode)
    }

    @Test
    fun modesAreHiddenWithoutVideo() {
        compose.onNodeWithText("Video").assertDoesNotExist()
    }

    @Test
    fun recordingShowsOnlyWhatWorks() {
        state = state.copy(canRecord = true, mode = CaptureMode.VIDEO)
        compose.onNodeWithContentDescription("Record video").performClick()
        assertEquals(1, actions.shutter)

        state = state.copy(engine = EngineState.Recording(paused = false), recordedSeconds = 65)
        compose.onNodeWithText("01:05").assertExists()
        compose.onNodeWithContentDescription("Pause recording").performClick()
        compose.onNodeWithContentDescription("Stop recording").performClick()
        assertEquals(1, actions.pause)
        assertEquals(2, actions.shutter)
        compose.onNodeWithText("Photo").assertDoesNotExist()
        compose.onNodeWithContentDescription("Settings").assertDoesNotExist()
        compose.onNodeWithContentDescription("Switch between front and back camera").assertDoesNotExist()

        state = state.copy(engine = EngineState.Recording(paused = true), recordedSeconds = 3_725)
        compose.onNodeWithText("1:02:05").assertExists()
        compose.onNodeWithContentDescription("Resume recording").assertExists()
    }

    @Test
    fun controlsStayInPlaceWhenRecordingStarts() {
        state = state.copy(canRecord = true, mode = CaptureMode.VIDEO)
        val before = compose.onNodeWithContentDescription("Zoom 1x").fetchSemanticsNode().boundsInRoot
        state = state.copy(engine = EngineState.Recording(paused = false), recordedSeconds = 0)
        compose.waitForIdle()
        assertEquals(before.top, compose.onNodeWithContentDescription("Zoom 1x").fetchSemanticsNode().boundsInRoot.top, 1f)
    }

    @Test
    fun videoOffersOnlyASteadyLight() {
        state = state.copy(canRecord = true, mode = CaptureMode.VIDEO)
        compose.onNodeWithContentDescription("Flash: off").performClick()
        compose.onNodeWithText("Auto").assertDoesNotExist()
        compose.onNodeWithText("Always lit").performClick()
        assertEquals(listOf(FlashMode.TORCH), actions.flash)
    }

    private fun centres(labels: List<String>): List<Offset> {
        compose.waitForIdle()
        return labels.map { label ->
            val node = compose.onNode(hasContentDescription(label) or hasText(label)).fetchSemanticsNode()
            node.positionInRoot + Offset(node.size.width / 2f, node.size.height / 2f)
        }
    }

    @Test
    fun controlsStayAtTheSameEndOfThePhoneInBothLandscapes() {
        state = state.copy(canRecord = true, canScan = true)
        landscape = true
        val top = listOf("Settings", "Privacy: private", "Timer: off", "Flash: off")
        val side = listOf(
            "Take photo", "Switch between front and back camera", "Scan", "Photo", "Video",
            "Zoom 1x", "Zoom 2x", "Adjust zoom and brightness",
        )
        for (group in listOf(top, side)) {
            displayDegrees = 90
            val normal = centres(group)
            displayDegrees = 270
            val reverse = centres(group)
            // Half a turn: whatever was to the right of the first control is now to its left, and so on.
            for (i in group.indices) {
                assertEquals("${group[i]} across", normal[i].x - normal[0].x, reverse[0].x - reverse[i].x, 3f)
                assertEquals("${group[i]} down", normal[i].y - normal[0].y, reverse[0].y - reverse[i].y, 3f)
            }
        }
        val (settings, shutter, preview) = centres(listOf("Settings", "Take photo")) +
            compose.onNodeWithTag("preview").fetchSemanticsNode().let {
                it.positionInRoot + Offset(it.size.width / 2f, it.size.height / 2f)
            }
        assertTrue("The shutter is at the camera's end", shutter.x < preview.x)
        assertTrue("The settings are on the wrong side", settings.y > preview.y)
    }

    @Test
    fun modeNamesStayOnOneLineWithTheLargestText() {
        state = state.copy(canRecord = true, canScan = true)
        landscape = true
        fontScale = 2f
        compose.waitForIdle()
        for (name in listOf("Scan", "Photo", "Video")) {
            val layouts = mutableListOf<TextLayoutResult>()
            compose.onNodeWithText(name, useUnmergedTree = true)
                .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
            val layout = layouts.single()
            assertEquals("$name lines", 1, layout.lineCount)
            assertTrue("$name is cut off", layout.size.width >= layout.multiParagraph.maxIntrinsicWidth)
        }
    }

    @Test
    fun everyModeCanBeReachedOnASmallScreenWithTheLargestText() {
        state = state.copy(canRecord = true, canScan = true, canUsePro = true, panorama = PanoramaState(isOffered = true))
        fontScale = 2f
        for (isLandscape in listOf(false, true)) {
            landscape = isLandscape
            for (mode in listOf("Scan", "Photo", "Pro", "Panorama", "Video")) {
                compose.onNodeWithText(mode).performScrollTo().assertIsDisplayed().performClick()
            }
        }
        assertEquals(CaptureMode.entries + CaptureMode.entries, actions.mode)
    }

    @Test
    fun theModeInUseIsInView() {
        fontScale = 2f
        state = state.copy(canRecord = true, canScan = true, canUsePro = true, mode = CaptureMode.VIDEO)
        compose.waitForIdle()
        val name = compose.onNodeWithText("Video").fetchSemanticsNode()
        val screen = compose.onRoot().fetchSemanticsNode().size.width
        assertTrue("${name.boundsInRoot}", name.boundsInRoot.width >= name.size.width - 1 && name.boundsInRoot.right <= screen)
    }

    @Test
    fun allPanelsLeaveRoomForTheMainControls() {
        fontScale = 2f
        state = state.copy(
            canRecord = true,
            canScan = true,
            canUsePro = true,
            mode = CaptureMode.PRO,
            pro = ProState(open = true),
            settings = AppSettings(series = SeriesKind.FOCUS, raw = RawChoice.WITH_PHOTO, rawExplained = true, histogram = true),
            controls = CaptureControls(zoom = 2f),
        )
        for ((isLandscape, degrees) in listOf(false to 0, true to 90, true to 270)) {
            landscape = isLandscape
            displayDegrees = degrees
            compose.waitForIdle()
            val shutter = compose.onNodeWithContentDescription("Take photo").assertIsDisplayed().fetchSemanticsNode()
            assertEquals("Shutter at $degrees", shutter.size.height.toFloat(), shutter.boundsInRoot.height, 1f)
            assertEquals("Shutter at $degrees", shutter.size.height, shutter.size.width)
            compose.onNodeWithText("Pro").assertIsDisplayed()
            compose.onNodeWithContentDescription("Settings").assertIsDisplayed()
            compose.onNodeWithContentDescription("Zoom 1x").assertIsDisplayed()
            // The panels scroll as one, up and down. The RAW choices also scroll sideways inside them.
            compose.onNodeWithText("RAW only").performScrollTo()
            compose.onNodeWithTag("panels").performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, 10_000f) }
            compose.onNodeWithText("RAW only").assertIsDisplayed()
            compose.onNodeWithText("Set far point", substring = true).performScrollTo().assertIsDisplayed()
        }
    }

    @Test
    fun aLongExposureCountsDown() {
        compose.mainClock.autoAdvance = false
        state = state.copy(mode = CaptureMode.PRO, canUsePro = true, exposingNs = 3_200_000_000)
        compose.mainClock.advanceTimeBy(100)
        compose.onNodeWithText("4 s").assertExists()
        compose.mainClock.advanceTimeBy(2_000)
        compose.onNodeWithText("2 s").assertExists()
        state = state.copy(exposingNs = null)
        compose.mainClock.advanceTimeBy(100)
        compose.onNodeWithText("2 s").assertDoesNotExist()
    }

    @Test
    fun manualExposureOffersNoAutomaticFlash() {
        val manual = ManualControls(ManualExposure(100, 1_000_000))
        state = state.copy(mode = CaptureMode.PRO, canUsePro = true, controls = CaptureControls(manual = manual))
        compose.onNodeWithContentDescription("Flash: off").performClick()
        compose.onNodeWithText("On").assertExists()
        compose.onNodeWithText("Auto").assertDoesNotExist()
    }

    @Test
    fun swipingFollowsTheTurnedModes() {
        state = state.copy(canRecord = true, canScan = true)
        landscape = true
        displayDegrees = 270
        compose.onNodeWithTag("preview").performTouchInput { swipe(percentOffset(0.6f, 0.5f), percentOffset(0.85f, 0.5f)) }
        assertEquals(listOf(CaptureMode.VIDEO), actions.mode)
    }

    @Test
    fun settingsOpen() {
        compose.onNodeWithContentDescription("Settings").performClick()
        assertEquals(1, openedSettings)
    }

    internal open class RecordedActions : CaptureActions {
        override val pro = object : ProActions {}
        override val aids = object : AidActions {}
        override val series = object : SeriesActions {}
        override val merge = object : MergeActions {}
        override val panorama = object : PanoramaActions {}
        var shutter = 0
        var pause = 0
        val mode = mutableListOf<CaptureMode>()
        var retry = 0
        var savedAsIs = 0
        var shown = 0
        var refused = 0
        val zoom = mutableListOf<Float>()
        val exposure = mutableListOf<Int>()
        val focus = mutableListOf<FocusPoint>()
        val flash = mutableListOf<FlashMode>()
        val timer = mutableListOf<Int>()
        val privacy = mutableListOf<PrivacyLevel>()

        override fun onShutter() { shutter++ }
        override fun onPause() { pause++ }
        override fun onMode(mode: CaptureMode) { this.mode += mode }
        override fun onZoom(zoom: Float) { this.zoom += zoom }
        override fun onLens(choice: LensChoice) = Unit
        override fun onFlipCamera() = Unit
        override fun onFocus(point: FocusPoint) { focus += point }
        override fun onExposure(evIndex: Int) { exposure += evIndex }
        override fun onFlash(mode: FlashMode) { flash += mode }
        override fun onTimer(seconds: Int) { timer += seconds }
        override fun onPrivacy(level: PrivacyLevel) { privacy += level }
        override fun onRetry() { retry++ }
        override fun onSaveAsIs() { savedAsIs++ }
        override fun onMessageShown() { shown++ }
        override fun onDoNotSave() { refused++ }
    }
}
