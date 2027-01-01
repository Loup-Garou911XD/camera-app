// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.feature.capture

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.DeviceConfigurationOverride
import androidx.compose.ui.test.FontScale
import androidx.compose.ui.test.ForcedSize
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasProgressBarRangeInfo
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.then
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.loupgarou911xd.camera.core.camera.EngineState
import io.github.loupgarou911xd.camera.core.camera.LensChoice
import io.github.loupgarou911xd.camera.core.camera.testLens
import io.github.loupgarou911xd.camera.core.settings.MergeChoice
import io.github.loupgarou911xd.camera.core.settings.PixelSize
import io.github.loupgarou911xd.camera.core.ui.CameraTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MergeViewTest {
    @get:Rule
    val compose = createComposeRule()

    private val lens = testLens()
    private var size by mutableStateOf(DpSize(320.dp, 640.dp))
    private var fontScale by mutableStateOf(1f)
    private var displayDegrees by mutableStateOf(0)
    /** Of the imitated screen, which is drawn smaller where the real one has no room for it. */
    private var density = Density(1f)
    private var state by mutableStateOf(
        CaptureUiState(
            engine = EngineState.Previewing,
            previewSize = PixelSize(1440, 1080),
            canRecord = true,
            canScan = true,
            canUsePro = true,
            lens = lens,
            choices = listOf(LensChoice(lens, 1f, "1x")),
            canFlip = true,
            shutterEnabled = true,
            merge = MergeState(isOffered = true),
        ),
    )

    private val actions = object : CaptureContentTest.RecordedActions() {
        override val merge = object : MergeActions {
            override fun onMerge(choice: MergeChoice) {
                state = state.copy(settings = state.settings.copy(merge = choice))
            }
        }
    }

    @Before
    fun setUp() = compose.setContent {
        CameraTheme {
            DeviceConfigurationOverride(
                DeviceConfigurationOverride.ForcedSize(size) then DeviceConfigurationOverride.FontScale(fontScale),
            ) {
                density = LocalDensity.current
                CaptureContent(
                    state = state,
                    actions = actions,
                    onOpenSettings = {},
                    onOpenLastShot = {},
                    displayDegrees = displayDegrees,
                    preview = { modifier -> Box(modifier) },
                )
            }
        }
    }

    private fun button() = compose.onNode(hasContentDescription("Night and HDR", substring = true))

    private fun boundsOf(label: String): Rect = compose.onNode(hasContentDescription(label, substring = true))
        .assertIsDisplayed().fetchSemanticsNode().boundsInRoot

    @Test
    fun theButtonTellsTheChoiceAndWhatTheNextPhotoWillBe() {
        compose.onNodeWithContentDescription("Night and HDR: Auto").assertIsDisplayed()
        val plain = picture()
        state = state.copy(merge = MergeState(isOffered = true, next = MergeKind.NIGHT))
        compose.onNodeWithContentDescription("Night and HDR: Auto. The next photo will be a night photo.").assertIsDisplayed()
        val night = picture()
        state = state.copy(merge = MergeState(isOffered = true, next = MergeKind.HDR))
        compose.onNodeWithContentDescription("Night and HDR: Auto. The next photo will be an HDR photo.").assertIsDisplayed()
        val hdr = picture()
        assertTrue("Each looks different", !plain.contentEquals(night) && !night.contentEquals(hdr) && !plain.contentEquals(hdr))
    }

    @Test
    fun theButtonShowsHowLongANightPhotoTakes() {
        val night = MergeState(isOffered = true, next = MergeKind.NIGHT)
        state = state.copy(merge = night.copy(seconds = 3))
        val label = "Night and HDR: Auto. The next photo will be a night photo."
        val button = compose.onNodeWithContentDescription("$label It takes about 3 seconds.").assertIsDisplayed().fetchSemanticsNode()
        // TalkBack would speak up by itself whenever one of these changes.
        assertFalse(SemanticsProperties.LiveRegion in button.config || SemanticsProperties.StateDescription in button.config)
        // The label says the time, so the figures below the symbol must not say it again.
        assertFalse("${button.config}", SemanticsProperties.Text in button.config)
        assertEquals("3 s", note().let(::layoutOf).layoutInput.text.text)
        state = state.copy(merge = night.copy(seconds = 1))
        compose.onNodeWithContentDescription("$label It takes about 1 second.").assertIsDisplayed()
        state = state.copy(merge = night)
        compose.onNodeWithContentDescription(label).assertIsDisplayed()
        compose.onNodeWithTag("note", useUnmergedTree = true).assertDoesNotExist()
    }

    @Test
    fun theTimeFitsIntoTheButtonAndNothingMoves() {
        for (scale in listOf(1f, 2f)) for ((screen, degrees) in SCREENS) {
            fontScale = scale
            size = screen
            displayDegrees = degrees
            state = state.copy(merge = MergeState(isOffered = true, next = MergeKind.NIGHT))
            compose.waitForIdle()
            val labels = listOf("Flash", "Timer", "Night and HDR", "Live aids", "Privacy", "Settings")
            val before = labels.map(::boundsOf)
            state = state.copy(merge = state.merge.copy(seconds = 10))
            compose.waitForIdle()
            val where = "$degrees degrees, text $scale"
            assertEquals(where, before, labels.map(::boundsOf))
            val circle = before[2]
            assertTrue("$where: $circle", circle.width >= with(density) { 48.dp.toPx() } - 1)
            val text = note()
            val box = text.boundsInRoot
            val symbol = compose.onNode(
                hasContentDescription("Night and HDR", substring = true) and !hasClickAction(), useUnmergedTree = true,
            ).fetchSemanticsNode().boundsInRoot
            assertTrue("$where: $symbol and $box", symbol.bottom <= box.top + 1)
            for (corner in listOf(box.topLeft, box.topRight, box.bottomLeft, box.bottomRight)) {
                val distance = (corner - circle.center).getDistance()
                assertTrue("$where: $corner is outside of $circle", distance <= circle.width / 2 + 1)
            }
            val layout = layoutOf(text)
            assertEquals("10 s", layout.layoutInput.text.text)
            val needed = "${layout.getLineRight(0)} x ${layout.getLineBottom(0)}"
            assertTrue(
                "$where: the text needs $needed and has ${box.size}",
                layout.lineCount == 1 && layout.getLineRight(0) <= box.width + 1 && layout.getLineBottom(0) <= box.height + 1,
            )
        }
    }

    /** The figures below the symbol, which only the eye gets. */
    private fun note() = compose.onNodeWithTag("note", useUnmergedTree = true).assertIsDisplayed().fetchSemanticsNode()

    private fun layoutOf(node: SemanticsNode): TextLayoutResult {
        val layouts = mutableListOf<TextLayoutResult>()
        node.config[SemanticsActions.GetTextLayoutResult].action!!(layouts)
        return layouts.single()
    }

    private fun picture(): IntArray = button().captureToImage().let { image ->
        IntArray(image.width * image.height).also { image.readPixels(it) }
    }

    @Test
    fun everyChoiceIsReachableOnASmallScreenWithTheLargestText() {
        fontScale = 2f
        for ((screen, degrees) in SCREENS) {
            size = screen
            displayDegrees = degrees
            for ((name, choice) in listOf("Night" to MergeChoice.NIGHT, "HDR" to MergeChoice.HDR, "Off" to MergeChoice.OFF, "Auto" to MergeChoice.AUTO)) {
                button().performClick()
                compose.onAllNodesWithContentDescription("Selected").assertCountEquals(1)
                compose.onNodeWithText(name).performScrollTo().assertIsDisplayed().performClick()
                compose.waitForIdle()
                assertEquals("$degrees", choice, state.settings.merge)
                compose.onNodeWithContentDescription("Night and HDR: $name").assertIsDisplayed()
            }
        }
    }

    @Test
    fun thereIsNoButtonWhereItDoesNotWork() {
        state = state.copy(merge = MergeState())
        button().assertDoesNotExist()
    }

    @Test
    fun sixButtonsFitOnASmallScreenWithTheLargestText() {
        fontScale = 2f
        val labels = listOf("Flash", "Timer", "Night and HDR", "Live aids", "Privacy", "Settings")
        for ((screen, degrees) in SCREENS) {
            size = screen
            displayDegrees = degrees
            compose.waitForIdle()
            val smallest = with(density) { 48.dp.toPx() } - 1
            val bounds = labels.map(::boundsOf)
            for ((label, box) in labels.zip(bounds)) {
                assertTrue("$label at $degrees is $box", box.width >= smallest && box.height >= smallest)
            }
            for ((i, a) in bounds.withIndex()) for (b in bounds.drop(i + 1)) {
                assertTrue("$a and $b at $degrees", !a.deflate(1f).overlaps(b.deflate(1f)))
            }
        }
    }

    @Test
    fun whileShotsAreTakenItSaysHoldStillAndNothingMoves() {
        state = state.copy(merge = MergeState(isOffered = true, next = MergeKind.NIGHT))
        compose.waitForIdle()
        val shutter = boundsOf("Take photo")
        val settings = boundsOf("Settings")
        compose.mainClock.autoAdvance = false
        state = state.copy(merge = MergeState(isOffered = true, next = MergeKind.NIGHT, progress = 0.4f))
        // Most HDR photos are ready before anybody could read it.
        compose.mainClock.advanceTimeBy(400)
        compose.onNodeWithText("Hold still").assertDoesNotExist()
        compose.mainClock.advanceTimeBy(200)
        compose.mainClock.autoAdvance = true
        val message = compose.onNodeWithText("Hold still").assertIsDisplayed().fetchSemanticsNode()
        assertEquals(LiveRegionMode.Assertive, message.config[SemanticsProperties.LiveRegion])
        compose.onNode(hasProgressBarRangeInfo(ProgressBarRangeInfo(0.4f, 0f..1f))).assertIsDisplayed()
        assertEquals(shutter, boundsOf("Stop"))
        assertEquals(settings, boundsOf("Settings"))
        button().assertIsNotEnabled()
        state = state.copy(merge = MergeState(isOffered = true, next = MergeKind.NIGHT))
        compose.onNodeWithText("Hold still").assertDoesNotExist()
    }

    private companion object {
        /** A small screen and its rotation, in all directions. */
        val SCREENS = listOf(DpSize(320.dp, 640.dp) to 0, DpSize(640.dp, 320.dp) to 90, DpSize(640.dp, 320.dp) to 270)
    }
}
