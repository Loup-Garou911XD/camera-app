// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.feature.settings

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.loupgarou911xd.camera.core.settings.AppSettings
import io.github.loupgarou911xd.camera.core.settings.PixelSize
import io.github.loupgarou911xd.camera.core.settings.StillFormat
import io.github.loupgarou911xd.camera.core.settings.VideoCodec
import io.github.loupgarou911xd.camera.core.settings.VideoProfile
import io.github.loupgarou911xd.camera.core.ui.CameraTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SettingsContentTest {
    @get:Rule
    val compose = createComposeRule()

    private var settings by mutableStateOf(AppSettings())
    private var locationRequests = 0

    private val uhd = VideoProfile(PixelSize(3840, 2160), 60, VideoCodec.H264, 60_000_000)
    private val fullHd = VideoProfile(PixelSize(1920, 1080), 30, VideoCodec.H264, 16_000_000)
    private val fullHdSmall = fullHd.copy(codec = VideoCodec.HEVC, bitRate = 9_600_000)

    private fun show(supportsHeic: Boolean = true, videoProfiles: List<VideoProfile> = listOf(uhd, fullHd, fullHdSmall)) = compose.setContent {
        CameraTheme {
            SettingsContent(
                settings = settings,
                supportsHeic = supportsHeic,
                videoProfiles = videoProfiles,
                onChange = { settings = it(settings) },
                onEnableLocation = { locationRequests++ },
                onChooseFolder = {},
                onExportReport = {},
                onBack = {},
            )
        }
    }

    /** Scrolls first, because a small screen does not show every entry at once. */
    private fun entry(title: String): SemanticsNodeInteraction {
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText(title))
        return compose.onNodeWithText(title)
    }

    @Test
    fun formatCanBeChanged() {
        show()
        entry("Photo format").performClick()
        compose.onNodeWithText("Large files", substring = true).assertExists()
        compose.onNodeWithText("HEIC").performClick()
        assertEquals(StillFormat.HEIC, settings.format)
    }

    @Test
    fun heicIsHiddenWithoutAnEncoder() {
        show(supportsHeic = false)
        entry("Photo format").performClick()
        compose.onNodeWithText("WebP").assertExists()
        compose.onNodeWithText("HEIC").assertDoesNotExist()
    }

    @Test
    fun locationIsRequestedOnlyWhenTurnedOn() {
        show()
        assertEquals(0, locationRequests)
        entry("Save location").performClick()
        assertEquals(1, locationRequests)
        assertEquals(false, settings.saveLocation)

        settings = settings.copy(saveLocation = true)
        compose.waitForIdle()
        entry("Save location").performClick()
        assertEquals(1, locationRequests)
        assertEquals(false, settings.saveLocation)
    }

    @Test
    fun switchesChangeTheirOwnSetting() {
        show()
        entry("Grid").performClick()
        assertEquals(AppSettings(grid = true), settings)
        entry("Level").performClick()
        assertEquals(AppSettings(grid = true, level = true), settings)
    }

    @Test
    fun videoQualityAndFormatAreChosenSeparately() {
        show()
        entry("Full HD, 30 frames per second").assertExists()
        entry("Video format").performClick()
        compose.onNodeWithText("HEVC").performClick()
        assertEquals(fullHdSmall, settings.video)

        // 4K has no HEVC here, so the format has to change with it.
        entry("Video quality").performClick()
        compose.onNodeWithText("4K, 60 frames per second").performClick()
        assertEquals(uhd, settings.video)
        compose.onNodeWithText("Video format").assertDoesNotExist()
    }

    @Test
    fun stabilisationCanBeTurnedOff() {
        show()
        entry("Steady video").performClick()
        assertEquals(AppSettings(stabilize = false), settings)
    }

    @Test
    fun autoLevelOffersTheQualityItNeeds() {
        show()
        compose.onNodeWithText("Photo quality").assertDoesNotExist()
        entry("Auto-level").performClick()
        assertEquals(AppSettings(autoLevel = true), settings)
        entry("Photo quality").assertExists()
    }

    @Test
    fun headsetButtonCanBeTurnedOff() {
        show()
        entry("Headset button").performClick()
        assertEquals(AppSettings(headsetShutter = false), settings)
    }

    @Test
    fun videoSettingsAreHiddenWithoutVideo() {
        show(videoProfiles = emptyList())
        compose.onNodeWithText("Video quality").assertDoesNotExist()
        compose.onNodeWithText("Steady video").assertDoesNotExist()
    }

    @Test
    fun searchFindsBySummaryToo() {
        show()
        compose.onNode(hasSetTextAction()).performTextInput("horizon")
        compose.onNodeWithText("Level").assertExists()
        compose.onNode(hasText("Grid")).assertDoesNotExist()
    }
}
