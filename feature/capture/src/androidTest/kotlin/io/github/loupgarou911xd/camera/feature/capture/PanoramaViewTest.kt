// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.feature.capture

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.DeviceConfigurationOverride
import androidx.compose.ui.test.FontScale
import androidx.compose.ui.test.ForcedSize
import androidx.compose.ui.test.LayoutDirection
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pinch
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.test.then
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.loupgarou911xd.camera.core.camera.CaptureControls
import io.github.loupgarou911xd.camera.core.camera.CaptureMode
import io.github.loupgarou911xd.camera.core.camera.EngineState
import io.github.loupgarou911xd.camera.core.camera.FlashMode
import io.github.loupgarou911xd.camera.core.camera.LensChoice
import io.github.loupgarou911xd.camera.core.camera.testLens
import io.github.loupgarou911xd.camera.core.imaging.Strip
import io.github.loupgarou911xd.camera.core.settings.PixelSize
import io.github.loupgarou911xd.camera.core.ui.CameraTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PanoramaViewTest {
    @get:Rule
    val compose = createComposeRule()

    private val lens = testLens()
    private val actions = CaptureContentTest.RecordedActions()
    private var size by mutableStateOf(UPRIGHT)
    private var fontScale by mutableStateOf(1f)
    private var direction by mutableStateOf(LayoutDirection.Ltr)
    private var displayDegrees by mutableStateOf(0)
    private var phoneDegrees by mutableStateOf<Int?>(null)

    /** Of the imitated screen, which is drawn smaller where the real one has no room for it. */
    private var density = Density(1f)
    private val felt = mutableListOf<HapticFeedbackType>()
    private val haptics = object : HapticFeedback {
        override fun performHapticFeedback(hapticFeedbackType: HapticFeedbackType) {
            felt += hapticFeedbackType
        }
    }
    private var state by mutableStateOf(
        CaptureUiState(
            engine = EngineState.Previewing,
            previewSize = PixelSize(1440, 1080),
            canRecord = true,
            canScan = true,
            canUsePro = true,
            mode = CaptureMode.PANORAMA,
            lens = lens,
            choices = listOf(LensChoice(lens, 1f, "1x"), LensChoice(testLens(id = "2"), 1f, "2x")),
            canFlip = true,
            shutterEnabled = true,
            // The user's own, which the camera does not use in this mode.
            controls = CaptureControls(zoom = 2f, flash = FlashMode.ON),
            merge = MergeState(isOffered = true, next = MergeKind.HDR),
            panorama = PanoramaState(isOffered = true),
        ),
    )

    @Before
    fun setUp() = compose.setContent {
        CameraTheme {
            DeviceConfigurationOverride(
                DeviceConfigurationOverride.ForcedSize(size) then DeviceConfigurationOverride.FontScale(fontScale) then
                    DeviceConfigurationOverride.LayoutDirection(direction),
            ) {
                density = LocalDensity.current
                CompositionLocalProvider(LocalHapticFeedback provides haptics) {
                    CaptureContent(
                        state = state,
                        actions = actions,
                        onOpenSettings = {},
                        onOpenLastShot = {},
                        displayDegrees = displayDegrees,
                        phoneDegrees = phoneDegrees,
                        preview = { modifier -> Box(modifier) },
                    )
                }
            }
        }
    }

    /** What the controller shows during a turn. */
    private fun turning(
        covered: Float = 60f,
        hint: Hint? = null,
        direction: Direction? = Direction.RIGHT,
        isEnding: Boolean = false,
        strip: Strip? = strip(100),
    ) {
        val advice = Advice(takesPhoto = false, hint, covered, direction, end = null)
        state = state.copy(panorama = PanoramaState(isOffered = true, isRunning = true, isEnding, advice, strip))
        compose.waitForIdle()
    }

    private fun idle() {
        state = state.copy(panorama = PanoramaState(isOffered = true))
        compose.waitForIdle()
    }

    /** Until the last panorama is saved, the shutter waits. */
    private fun saving() {
        state = state.copy(shutterEnabled = false, panorama = PanoramaState(isOffered = true, isSaving = true))
        compose.waitForIdle()
    }

    /** Red on the left and blue on the right. */
    private fun strip(width: Int) =
        Strip(width, 96, IntArray(width * 96) { (if (it % width < width / 2) Color.Red else Color.Blue).toArgb() })

    private fun boundsOf(label: String): Rect = compose.onNode(hasContentDescription(label) or hasText(label))
        .assertIsDisplayed().fetchSemanticsNode().boundsInRoot

    private fun boundsOfTag(tag: String): Rect =
        compose.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot

    /** The strip is made aside, so it can come a moment later than the rest. */
    private fun stripBounds(): Rect {
        compose.waitUntil(5_000) {
            compose.onAllNodesWithTag("strip", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        }
        return boundsOfTag("strip")
    }

    /** The row is empty during a turn, but keeps its place. */
    private fun topOfModes() = compose.onNodeWithTag("modes").fetchSemanticsNode().positionInRoot.y

    private fun arrows() = listOf("arrow left", "arrow right").filter {
        compose.onAllNodesWithTag(it, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    }

    private fun screens(check: () -> Unit) {
        for ((screen, degrees) in listOf(UPRIGHT to 0, SIDEWAYS to 90, SIDEWAYS to 270)) {
            size = screen
            displayDegrees = degrees
            compose.waitForIdle()
            check()
        }
    }

    @Test
    fun theModeIsInTheRowOnlyWhereItIsOffered() {
        state = state.copy(mode = CaptureMode.PHOTO)
        compose.onNodeWithText("Panorama").performScrollTo().performClick()
        assertEquals(listOf(CaptureMode.PANORAMA), actions.mode)
        state = state.copy(panorama = PanoramaState(isOffered = false))
        compose.onNodeWithText("Panorama").assertDoesNotExist()
        state = state.copy(panorama = PanoramaState(isOffered = true), canChangeMode = false)
        compose.onNodeWithText("Panorama").assertDoesNotExist()
    }

    @Test
    fun fiveModesCanBeReachedOnASmallScreenWithTheLargestText() {
        fontScale = 2f
        screens {
            actions.mode.clear()
            for (mode in listOf("Scan", "Photo", "Pro", "Panorama", "Video")) {
                compose.onNodeWithText(mode).performScrollTo().assertIsDisplayed().performClick()
            }
            assertEquals(CaptureMode.entries.toList(), actions.mode)
        }
    }

    @Test
    fun swipingReachesItToo() {
        state = state.copy(mode = CaptureMode.PRO)
        compose.onNodeWithTag("preview").performTouchInput { swipeLeft() }
        assertEquals(listOf(CaptureMode.PANORAMA), actions.mode)
    }

    @Test
    fun theFirstHintSaysHowToBegin() {
        compose.onNodeWithText(FIRST).assertIsDisplayed()
        state = state.copy(mode = CaptureMode.PHOTO)
        compose.onNodeWithText(FIRST).assertDoesNotExist()
    }

    @Test
    fun everyHintHasWordsInOneLiveRegion() {
        val node = compose.onNodeWithTag("hint")
        val id = node.fetchSemanticsNode().id
        fun check(words: String) {
            val now = node.assertIsDisplayed().fetchSemanticsNode()
            assertEquals(words, now.config[SemanticsProperties.Text].single().text)
            assertTrue("Not spoken", now.config.getOrNull(SemanticsProperties.LiveRegion) != null)
            // Only a change of the same text is spoken.
            assertEquals(id, now.id)
        }
        check(FIRST)
        state = state.copy(panorama = PanoramaState(isOffered = true, isRunning = true))
        compose.waitForIdle()
        check("Hold still")
        for ((hint, words) in listOf(
            Hint.TURN to "Turn slowly to the left or right",
            Hint.SLOWER to "Slower",
            Hint.HIGHER to "Higher",
            Hint.LOWER to "Lower",
            Hint.LEVEL to "Hold the phone level",
        )) {
            turning(hint = hint)
            check(words)
        }
        turning(direction = Direction.LEFT)
        check("Keep turning left")
        turning(direction = Direction.RIGHT)
        check("Keep turning right")
        // Also after a second press, whatever the last hint was.
        turning(hint = Hint.HIGHER, isEnding = true)
        check("Joining the photos")
        assertEquals(emptyList<String>(), arrows())
        saving()
        check("Saving the panorama")
        idle()
        check(FIRST)
    }

    @Test
    fun tooFastIsSpokenAtOnce() {
        turning(hint = Hint.SLOWER)
        assertEquals(LiveRegionMode.Assertive, compose.onNodeWithTag("hint").fetchSemanticsNode().config[SemanticsProperties.LiveRegion])
    }

    @Test
    fun progressIsSpokenEvery30Degrees() {
        turning(covered = 0f, direction = null, strip = null)
        val node = compose.onNodeWithTag("progress")
        val id = node.fetchSemanticsNode().id
        for ((covered, words) in listOf(
            0f to "0° of 180°", 29.9f to "0° of 180°", 50f to "30° of 180°", 89f to "60° of 180°",
            90f to "90° of 180°", 180f to "180° of 180°",
        )) {
            turning(covered = covered)
            val now = node.assertIsDisplayed().fetchSemanticsNode()
            assertEquals(words, now.config[SemanticsProperties.Text].single().text)
            assertEquals(LiveRegionMode.Polite, now.config[SemanticsProperties.LiveRegion])
            assertEquals(id, now.id)
        }
        idle()
        node.assertDoesNotExist()
    }

    @Test
    fun theArrowPointsBothWaysUntilTheDirectionIsKnown() {
        assertEquals(emptyList<String>(), arrows())
        for (written in LayoutDirection.entries) {
            direction = written
            screens {
                turning(direction = null)
                assertEquals(listOf("arrow left", "arrow right"), arrows())
                val strip = stripBounds()
                assertTrue(boundsOfTag("arrow left").right <= strip.left && strip.right <= boundsOfTag("arrow right").left)
                turning(direction = Direction.LEFT)
                assertEquals(listOf("arrow left"), arrows())
                turning(direction = Direction.RIGHT)
                assertEquals(listOf("arrow right"), arrows())
            }
        }
    }

    @Test
    fun theStripGrowsToTheSideOfTheTurn() {
        for (written in LayoutDirection.entries) {
            direction = written
            screens {
                for (side in Direction.entries) {
                    turning(direction = side, strip = strip(100))
                    var before = stripBounds()
                    for (width in listOf(150, 220)) {
                        turning(direction = side, strip = strip(width))
                        compose.waitUntil(5_000) { stripBounds().width > before.width + 1 }
                        val after = stripBounds()
                        val isRight = side == Direction.RIGHT
                        val where = "$side $displayDegrees $written: $before $after"
                        assertEquals(where, if (isRight) before.left else before.right, if (isRight) after.left else after.right, 1f)
                        assertEquals(where, before.height, after.height, 1f)
                        val arrow = boundsOfTag(if (isRight) "arrow right" else "arrow left")
                        assertTrue(where, if (isRight) arrow.left >= after.right else arrow.right <= after.left)
                        before = after
                    }
                    // The picture itself is never mirrored.
                    val pixels = compose.onNodeWithTag("strip", useUnmergedTree = true).captureToImage().toPixelMap()
                    assertEquals(Color.Red, pixels[pixels.width / 4, pixels.height / 2])
                    assertEquals(Color.Blue, pixels[pixels.width * 3 / 4, pixels.height / 2])
                }
            }
        }
    }

    @Test
    fun aVeryLongStripStaysOnTheScreenWithItsArrow() {
        screens {
            turning(strip = strip(3_000))
            val screen = compose.onNodeWithTag("guide").fetchSemanticsNode().boundsInRoot
            assertTrue(stripBounds().left >= screen.left && boundsOfTag("arrow right").right <= screen.right + 1)
            assertTrue(boundsOfTag("arrow right").width >= with(density) { 24.dp.toPx() } - 1)
        }
    }

    /** With rotation locked, the screen does not turn with the phone, but the world is still upright. */
    @Test
    fun theStripStaysUprightInTheWorldIfTheScreenDoesNotTurn() {
        for ((degrees, isUpwards) in listOf(90 to true, 270 to false)) {
            phoneDegrees = degrees
            turning(strip = strip(150))
            val strip = stripBounds()
            val arrow = boundsOfTag("arrow right")
            assertTrue("$strip", strip.height > strip.width)
            // Right in the world is up on the screen of a phone that was turned clockwise.
            assertTrue("$degrees: $strip $arrow", if (isUpwards) arrow.bottom <= strip.top + 1 else arrow.top >= strip.bottom - 1)
        }
        phoneDegrees = 0
        turning(strip = strip(150))
        assertTrue(stripBounds().let { it.width > it.height })
        size = SIDEWAYS
        displayDegrees = 90
        phoneDegrees = 270
        turning(strip = strip(150))
        assertTrue(stripBounds().let { it.width > it.height })
    }

    @Test
    fun theShutterStartsAndStops() {
        compose.onNodeWithContentDescription("Start panorama").performClick()
        turning()
        compose.onNodeWithContentDescription("Stop panorama").performClick()
        assertEquals(2, actions.shutter)
        turning(isEnding = true)
        state = state.copy(shutterEnabled = false)
        compose.onNodeWithContentDescription("Stop panorama").assertIsNotEnabled()
        state = state.copy(panorama = PanoramaState(isOffered = true), shutterEnabled = true, countdown = 2)
        compose.onNodeWithContentDescription("Stop timer").assertIsDisplayed()
    }

    @Test
    fun flashZoomNightAndHdrAreNeitherShownNorReachable() {
        val hidden = listOf("Flash", "Zoom", "zoom", "Night")
        fun shown() = hidden.filter {
            compose.onAllNodesWithContentDescription(it, substring = true).fetchSemanticsNodes().isNotEmpty()
        }
        assertEquals(emptyList<String>(), shown())
        compose.onNodeWithContentDescription("Adjust brightness").performClick()
        assertEquals(emptyList<String>(), shown())
        compose.onNodeWithText("Brightness", substring = true).assertIsDisplayed()
        compose.onNodeWithTag("preview").performTouchInput {
            pinch(
                percentOffset(0.45f, 0.3f), percentOffset(0.2f, 0.3f),
                percentOffset(0.55f, 0.3f), percentOffset(0.8f, 0.3f),
            )
        }
        assertEquals(emptyList<Float>(), actions.zoom)
        turning()
        assertEquals(emptyList<String>(), shown())

        state = state.copy(mode = CaptureMode.PHOTO, panorama = PanoramaState(isOffered = true))
        compose.onNodeWithContentDescription("Flash: on").assertIsDisplayed()
        compose.onNodeWithText("Zoom 2.0x").assertIsDisplayed()
        compose.onNodeWithContentDescription("Night and HDR", substring = true).assertIsDisplayed()
    }

    @Test
    fun brightnessCanStillBeDragged() {
        compose.onNodeWithTag("preview").performTouchInput { swipeUp(centerY * 0.8f, height * 0.1f) }
        assertTrue("${actions.exposure}", actions.exposure.last() > 0)
    }

    @Test
    fun nothingMovesWhenTheTurnBeginsOrTheStripGrows() {
        for (scale in listOf(1f, 2f)) {
            fontScale = scale
            screens {
                idle()
                val modes = topOfModes()
                val shutter = boundsOf("Start panorama")
                val others = listOf("Adjust brightness", "Timer: off", "Settings").associateWith(::boundsOf)
                fun check(button: String = "Stop panorama") {
                    assertEquals(shutter, boundsOf(button))
                    assertEquals(modes, topOfModes())
                    for ((label, bounds) in others) assertEquals(label, bounds, boundsOf(label))
                }
                state = state.copy(panorama = PanoramaState(isOffered = true, isRunning = true))
                check()
                turning(hint = Hint.TURN, direction = null, strip = null)
                check()
                turning(strip = strip(100))
                stripBounds()
                check()
                turning(hint = Hint.LEVEL, strip = strip(3_000))
                check()
                saving()
                check("Start panorama")
                state = state.copy(shutterEnabled = true)
            }
        }
    }

    @Test
    fun whatIsShownDoesNotOverlapWithTheLargestText() {
        fontScale = 2f
        screens {
            for (step in listOf(::idle, ::saving, { turning(hint = Hint.TURN, direction = null) }, { turning(hint = Hint.LEVEL, strip = strip(300)) })) {
                step()
                val whole = compose.onNodeWithTag("guide").assertIsDisplayed().fetchSemanticsNode()
                val guide = whole.boundsInRoot
                assertEquals("Cut off", whole.size.height.toFloat(), guide.height, 1f)
                val shutter = if (state.panorama.isRunning) "Stop panorama" else "Start panorama"
                if (!state.panorama.isRunning) {
                    val modes = compose.onNodeWithTag("modes").fetchSemanticsNode().boundsInRoot
                    assertTrue("Modes at $displayDegrees: $guide $modes", !guide.deflate(1f).overlaps(modes))
                }
                for (label in listOf(shutter, "Adjust brightness", "Timer: off", "Settings", "Privacy: private")) {
                    assertTrue("$label at $displayDegrees: $guide", !guide.deflate(1f).overlaps(boundsOf(label)))
                }
                val layouts = mutableListOf<TextLayoutResult>()
                compose.onNodeWithTag("hint").performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
                val text = layouts.single()
                assertTrue("Lower than its text at $displayDegrees", text.size.height >= text.multiParagraph.height)
                for (line in 0 until text.lineCount) {
                    assertTrue("Line $line is cut off at $displayDegrees", text.getLineRight(line) - text.getLineLeft(line) <= text.size.width)
                }
            }
        }
    }

    @Test
    fun choicesThatWouldBeIgnoredAreOffDuringTheTurn() {
        val labels = listOf("Timer: off", "Privacy: private", "Live aids", "Adjust brightness")
        fun node(label: String) = compose.onNode(hasContentDescription(label, substring = true))
        for (label in labels) node(label).assertIsEnabled()
        turning()
        for (label in labels) node(label).assertIsNotEnabled()
    }

    @Test
    fun everyPhotoIsFeltOnceAndTheEndTwice() {
        compose.mainClock.autoAdvance = false
        fun show(change: () -> Unit) {
            change()
            compose.mainClock.advanceTimeBy(100)
        }
        show { turning(covered = 0f, direction = null, strip = null) }
        show { turning(covered = 50f) }
        val photo = felt.single()
        show { turning(covered = 180f, isEnding = true) }
        assertEquals("The first of two", 2, felt.size)
        // The turn may be over before the second.
        show { idle() }
        assertEquals(listOf(HapticFeedbackType.LongPress, HapticFeedbackType.LongPress), felt.drop(1))
        assertTrue("Told apart also by strength", photo != HapticFeedbackType.LongPress)
        compose.mainClock.advanceTimeBy(1_000)
        assertEquals(3, felt.size)
    }

    @Test
    fun everyNewPhotoIsFelt() {
        turning(covered = 0f, hint = Hint.TURN, direction = null, strip = null)
        assertEquals(emptyList<HapticFeedbackType>(), felt)
        turning(covered = 50f, direction = null)
        turning(covered = 50f, hint = Hint.SLOWER)
        assertEquals(1, felt.size)
        turning(covered = 65f)
        assertEquals(2, felt.size)
    }

    private fun isGuideDrawn(): Boolean {
        val pixels = compose.onNodeWithTag("guide").captureToImage().toPixelMap()
        return (0 until pixels.height).any { y -> (0 until pixels.width).any { x -> pixels[x, y] != Color.Black } }
    }

    @Test
    fun theCountdownIsNotCovered() {
        for (scale in listOf(1f, 2f)) {
            fontScale = scale
            screens {
                assertTrue(isGuideDrawn())
                val id = compose.onNodeWithTag("hint").fetchSemanticsNode().id
                state = state.copy(countdown = 3)
                compose.waitForIdle()
                compose.onNodeWithText("3").assertIsDisplayed()
                val guide = boundsOfTag("guide")
                // The big number itself may be in the picture of the guide's place.
                assertTrue("Text over the countdown", !boundsOf("3").overlaps(guide) || !isGuideDrawnBeside(boundsOf("3"), guide))
                state = state.copy(countdown = null)
                compose.waitForIdle()
                assertEquals("Only a change of the same text is spoken", id, compose.onNodeWithTag("hint").fetchSemanticsNode().id)
                assertTrue(isGuideDrawn())
            }
        }
    }

    /** Whether anything but the countdown is drawn where the guide is. */
    private fun isGuideDrawnBeside(number: Rect, guide: Rect): Boolean {
        val pixels = compose.onNodeWithTag("guide").captureToImage().toPixelMap()
        return (0 until pixels.height).any { y ->
            (0 until pixels.width).any { x ->
                val at = Offset(guide.left + x, guide.top + y)
                !number.inflate(2f).contains(at) && pixels[x, y] != Color.Black
            }
        }
    }

    @Test
    fun anOrdinaryPhotoIsNotCalledJoining() {
        state = state.copy(panorama = PanoramaState(isOffered = true, isRunning = true, isEnding = true, isOrdinary = true))
        compose.onNodeWithText("Hold still").assertIsDisplayed()
    }

    @Test
    fun anOpenSliderLeavesRoomForTheHints() {
        fontScale = 2f
        compose.onNodeWithContentDescription("Adjust brightness").performClick()
        screens {
            idle()
            compose.onNodeWithText("Brightness", substring = true).assertExists()
            // What does not fit can be scrolled to.
            val hint = compose.onNodeWithTag("hint").fetchSemanticsNode()
            val hasRoom = hint.boundsInRoot.height >= textHeight() - 1
            assertTrue("$displayDegrees: $hint", hasRoom || SemanticsProperties.VerticalScrollAxisRange in hint.config)
            for (words in listOf(Hint.TURN, Hint.LEVEL)) {
                turning(hint = words)
                compose.onNodeWithText("Brightness", substring = true).assertDoesNotExist()
                assertTrue("$displayDegrees $words", compose.onNodeWithTag("hint").fetchSemanticsNode().boundsInRoot.height >= textHeight() - 1)
                boundsOf("90° of 180°".takeIf { state.panorama.advice!!.covered >= 90 } ?: "60° of 180°")
            }
            idle()
        }
    }

    private fun textHeight(): Float {
        val layouts = mutableListOf<TextLayoutResult>()
        compose.onNodeWithTag("hint").performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        return layouts.single().multiParagraph.height
    }

    @Test
    fun theHistogramIsNeverCovered() {
        state = state.copy(aids = AidState(histogram = IntArray(64) { it + 1 }))
        for (scale in listOf(1f, 2f)) {
            fontScale = scale
            screens {
                idle()
                val guide = boundsOfTag("guide")
                val histogram = compose.onNodeWithContentDescription("Histogram", substring = true, ignoreCase = true)
                assertTrue("$displayDegrees at $scale", !guide.deflate(1f).overlaps(histogram.assertIsDisplayed().fetchSemanticsNode().boundsInRoot))
                turning()
                histogram.assertDoesNotExist()
            }
        }
    }

    @Test
    fun whatIsOpenWhenATurnBeginsStaysClosedAfterwards() {
        for ((button, content) in listOf("Privacy: private" to "Close", "Timer: off" to "3 seconds", "Live aids: off" to "Zebra")) {
            compose.onNodeWithContentDescription(button).performClick()
            compose.onNodeWithText(content, substring = true).assertExists()
            turning()
            compose.onNodeWithText(content, substring = true).assertDoesNotExist()
            idle()
            compose.onNodeWithText(content, substring = true).assertDoesNotExist()
        }
    }

    @Test
    fun aLineShowsDuringTheTurnHowLevelThePhoneIs() {
        fontScale = 2f
        screens {
            turning(covered = 150f)
            val line = boundsOfTag("level")
            assertEquals("$displayDegrees", with(density) { 64.dp.toPx() }, line.width, 2f)
            assertEquals("$displayDegrees", with(density) { 32.dp.toPx() }, line.height, 2f)
        }
        idle()
        compose.onNodeWithTag("level", useUnmergedTree = true).assertDoesNotExist()
    }

    private companion object {
        const val FIRST = "Press the shutter, then turn slowly. Start where the light is average."
        val UPRIGHT = DpSize(320.dp, 640.dp)
        val SIDEWAYS = DpSize(640.dp, 320.dp)
    }
}
