// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.feature.capture

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.test.DeviceConfigurationOverride
import androidx.compose.ui.test.FontScale
import androidx.compose.ui.test.ForcedSize
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.then
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.loupgarou911xd.camera.core.camera.CaptureMode
import io.github.loupgarou911xd.camera.core.camera.EngineState
import io.github.loupgarou911xd.camera.core.camera.LensChoice
import io.github.loupgarou911xd.camera.core.camera.testLens
import io.github.loupgarou911xd.camera.core.settings.PixelSize
import io.github.loupgarou911xd.camera.core.ui.CameraTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MessagePlaceTest {
    @get:Rule
    val compose = createComposeRule()

    private val lens = testLens()
    private val actions = CaptureContentTest.RecordedActions()
    private var size by mutableStateOf(DpSize(320.dp, 640.dp))
    private var fontScale by mutableStateOf(1f)
    private var displayDegrees by mutableStateOf(0)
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
            panorama = PanoramaState(isOffered = true),
        ),
    )

    @Before
    fun setUp() = compose.setContent {
        CameraTheme {
            DeviceConfigurationOverride(
                DeviceConfigurationOverride.ForcedSize(size) then DeviceConfigurationOverride.FontScale(fontScale),
            ) {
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

    private fun boundsOf(label: String): Rect = compose.onNode(hasContentDescription(label) or hasText(label))
        .assertIsDisplayed().fetchSemanticsNode().boundsInRoot

    @Test
    fun aMessageNeitherMovesNorCoversTheMainControls() {
        val resources = InstrumentationRegistry.getInstrumentation().targetContext.resources
        val messages = listOf(
            CaptureMessage.Note(R.string.panorama_does_not_fit) to R.string.panorama_does_not_fit,
            CaptureMessage.RecordingWithoutSound to R.string.recording_without_sound,
        )
        val shutters = mapOf(
            CaptureMode.PHOTO to "Take photo", CaptureMode.PRO to "Take photo",
            CaptureMode.PANORAMA to "Start panorama", CaptureMode.VIDEO to "Record video",
        )
        for ((screen, degrees) in listOf(DpSize(320.dp, 640.dp) to 0, DpSize(640.dp, 320.dp) to 90, DpSize(640.dp, 320.dp) to 270)) {
            for (scale in listOf(1f, 2f)) for ((mode, shutter) in shutters) {
                size = screen
                displayDegrees = degrees
                fontScale = scale
                state = state.copy(mode = mode, message = null)
                compose.waitForIdle()
                val controls = listOf(shutter, "Settings", "Timer: off", "Privacy: private")
                val before = controls.associateWith(::boundsOf)
                for ((message, text) in messages) {
                    state = state.copy(message = message)
                    compose.waitForIdle()
                    val shown = boundsOf(resources.getString(text))
                    for ((label, bounds) in before) {
                        val where = "$label in $mode at $degrees with text x$scale"
                        assertEquals("$where moved", bounds, boundsOf(label))
                        assertTrue("$where is covered: $shown $bounds", !shown.overlaps(bounds))
                    }
                    state = state.copy(message = null)
                    compose.waitForIdle()
                }
            }
        }
    }
}
