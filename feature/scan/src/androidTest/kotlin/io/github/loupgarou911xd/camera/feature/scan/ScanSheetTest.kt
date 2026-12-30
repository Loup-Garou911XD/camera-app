// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.feature.scan

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.loupgarou911xd.camera.core.ui.CameraTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ScanSheetTest {
    @get:Rule
    val compose = createComposeRule()

    private val done = mutableListOf<String>()

    private fun show(raw: String) {
        compose.setContent {
            CameraTheme {
                ScanSheetContent(
                    content = ScanContent.parse(raw),
                    onCopy = { done += "copy" },
                    onShare = { done += "share" },
                    onOpen = { done += "open $it" },
                )
            }
        }
        compose.waitForIdle()
        assertTrue("$done", done.isEmpty())
    }

    @Test
    fun linkShowsWhereItLeadsAndOpensOnlyOnRequest() {
        show("https://bank.example@evil.example/login")
        compose.onNodeWithText("https://bank.example@evil.example/login").assertIsDisplayed()
        compose.onNodeWithText("Leads to evil.example").assertIsDisplayed()
        compose.onNodeWithText("Open").performClick()
        assertEquals(listOf("open https://bank.example@evil.example/login"), done)
    }

    @Test
    fun textCanBeCopiedAndSharedButNotOpened() {
        show("tel:112")
        compose.onNodeWithText("Open").assertDoesNotExist()
        compose.onNodeWithText("Copy").performClick()
        compose.onNodeWithText("Share").performClick()
        assertEquals(listOf("copy", "share"), done)
    }

    @Test
    fun longTextScrollsAndLeavesTheButtonsInReach() {
        show("word ".repeat(1_400))
        compose.onNode(hasScrollAction()).assertIsDisplayed()
        compose.onNodeWithText("Copy").assertIsDisplayed()
        compose.onNodeWithText("Share").assertIsDisplayed()
    }
}
