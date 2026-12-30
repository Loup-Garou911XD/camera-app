// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.feature.settings

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.loupgarou911xd.camera.core.settings.AppSettings
import io.github.loupgarou911xd.camera.core.settings.StillFormat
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

    private fun show(supportsHeic: Boolean = true) = compose.setContent {
        CameraTheme {
            SettingsContent(
                settings = settings,
                supportsHeic = supportsHeic,
                onChange = { settings = it(settings) },
                onEnableLocation = { locationRequests++ },
                onChooseFolder = {},
                onExportReport = {},
                onBack = {},
            )
        }
    }

    @Test
    fun formatCanBeChanged() {
        show()
        compose.onNodeWithText("Photo format").performClick()
        compose.onNodeWithText("Large files", substring = true).assertExists()
        compose.onNodeWithText("HEIC").performClick()
        assertEquals(StillFormat.HEIC, settings.format)
    }

    @Test
    fun heicIsHiddenWithoutAnEncoder() {
        show(supportsHeic = false)
        compose.onNodeWithText("Photo format").performClick()
        compose.onNodeWithText("WebP").assertExists()
        compose.onNodeWithText("HEIC").assertDoesNotExist()
    }

    @Test
    fun locationIsRequestedOnlyWhenTurnedOn() {
        show()
        assertEquals(0, locationRequests)
        compose.onNodeWithText("Save location").performClick()
        assertEquals(1, locationRequests)
        assertEquals(false, settings.saveLocation)

        settings = settings.copy(saveLocation = true)
        compose.waitForIdle()
        compose.onNodeWithText("Save location").performClick()
        assertEquals(1, locationRequests)
        assertEquals(false, settings.saveLocation)
    }

    @Test
    fun switchesChangeTheirOwnSetting() {
        show()
        compose.onNodeWithText("Grid").performClick()
        assertEquals(AppSettings(grid = true), settings)
        compose.onNodeWithText("Level").performClick()
        assertEquals(AppSettings(grid = true, level = true), settings)
    }

    @Test
    fun searchFindsBySummaryToo() {
        show()
        compose.onNode(hasSetTextAction()).performTextInput("horizon")
        compose.onNodeWithText("Level").assertExists()
        compose.onNode(hasText("Grid")).assertDoesNotExist()
    }
}
