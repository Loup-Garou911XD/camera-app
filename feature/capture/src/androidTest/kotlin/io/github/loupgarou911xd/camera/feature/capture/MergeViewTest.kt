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
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.DeviceConfigurationOverride
import androidx.compose.ui.test.FontScale
import androidx.compose.ui.test.ForcedSize
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasProgressBarRangeInfo
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.then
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

    private fun moon() = compose.onNode(hasContentDescription("Night photos", substring = true))

    private fun boundsOf(label: String): Rect = compose.onNode(hasContentDescription(label, substring = true))
        .assertIsDisplayed().fetchSemanticsNode().boundsInRoot

    @Test
    fun theMoonTellsTheChoiceAndWhetherItIsLit() {
        compose.onNodeWithContentDescription("Night photos: auto").assertIsDisplayed()
        state = state.copy(merge = MergeState(isOffered = true, next = MergeKind.NIGHT))
        compose.onNodeWithContentDescription("Night photos: auto. The next photo will be one.").assertIsDisplayed()
    }

    @Test
    fun itIsChosenFromAMenu() {
        for ((name, choice) in listOf("On" to MergeChoice.NIGHT, "Off" to MergeChoice.OFF, "Auto" to MergeChoice.AUTO)) {
            moon().performClick()
            compose.onNodeWithText(name).performClick()
            compose.waitForIdle()
            assertEquals(choice, state.settings.merge)
        }
    }

    @Test
    fun thereIsNoMoonWhereItDoesNotWork() {
        state = state.copy(merge = MergeState())
        moon().assertDoesNotExist()
    }

    @Test
    fun sixButtonsFitOnASmallScreenWithTheLargestText() {
        fontScale = 2f
        val labels = listOf("Flash", "Timer", "Night photos", "Live aids", "Privacy", "Settings")
        for ((screen, degrees) in listOf(DpSize(320.dp, 640.dp) to 0, DpSize(640.dp, 320.dp) to 90, DpSize(640.dp, 320.dp) to 270)) {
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
        state = state.copy(merge = MergeState(isOffered = true, next = MergeKind.NIGHT, progress = 0.4f))
        val message = compose.onNodeWithText("Hold still").assertIsDisplayed().fetchSemanticsNode()
        assertEquals(LiveRegionMode.Assertive, message.config[SemanticsProperties.LiveRegion])
        compose.onNode(hasProgressBarRangeInfo(ProgressBarRangeInfo(0.4f, 0f..1f))).assertIsDisplayed()
        assertEquals(shutter, boundsOf("Stop"))
        assertEquals(settings, boundsOf("Settings"))
        moon().assertIsNotEnabled()
        state = state.copy(merge = MergeState(isOffered = true, next = MergeKind.NIGHT))
        compose.onNodeWithText("Hold still").assertDoesNotExist()
    }
}
