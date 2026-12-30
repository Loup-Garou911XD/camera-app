// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera

import android.Manifest
import android.app.KeyguardManager
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** What somebody holding the locked phone can and cannot do. */
@RunWith(AndroidJUnit4::class)
class LockScreenTest {
    @get:Rule(order = 0)
    val permission: GrantPermissionRule = GrantPermissionRule.grant(Manifest.permission.CAMERA)

    @get:Rule(order = 1)
    val compose = createEmptyComposeRule()

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val keyguard = context.getSystemService(KeyguardManager::class.java)
    private val before = mutableSetOf<Uri>()
    private var hasPin = false

    @Before
    fun lock() {
        // This sets a PIN, which must never happen on somebody's own phone.
        assumeTrue(Build.HARDWARE == "ranchu" && !keyguard.isDeviceSecure)
        before += photos()
        shell("locksettings set-pin $PIN")
        hasPin = true
        sleepAndWake()
        waitFor("the lock screen") { keyguard.isDeviceLocked }
    }

    @After
    fun unlock() {
        if (!hasPin) return
        shell("locksettings clear --old $PIN")
        shell("input keyevent KEYCODE_WAKEUP")
        shell("wm dismiss-keyguard")
        (photos() - before).forEach { context.contentResolver.delete(it, null, null) }
    }

    private fun shell(command: String): String {
        val output = InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(command)
        return ParcelFileDescriptor.AutoCloseInputStream(output).use { it.readBytes().decodeToString() }
    }

    private fun sleepAndWake() {
        shell("input keyevent KEYCODE_SLEEP")
        Thread.sleep(1_000)
        shell("input keyevent KEYCODE_WAKEUP")
    }

    private fun waitFor(what: String, seconds: Int = 10, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + seconds * 1_000
        while (!condition()) {
            assertTrue("Timed out waiting for $what", System.currentTimeMillis() < deadline)
            Thread.sleep(100)
        }
    }

    /** Without storage permission this lists only the app's own photos. */
    private fun photos(): Set<Uri> {
        val images = MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        return context.contentResolver.query(images, arrayOf(MediaStore.MediaColumns._ID), null, null, null)?.use {
            buildSet { while (it.moveToNext()) add(ContentUris.withAppendedId(images, it.getLong(0))) }
        }.orEmpty()
    }

    private fun openCamera(): ActivityScenario<ComponentActivity> {
        val intent = Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA_SECURE)
            .setPackage(context.packageName)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return ActivityScenario.launch(intent)
    }

    private fun takePhoto() {
        compose.waitUntil(10_000) {
            compose.onAllNodes(hasContentDescription("Take photo") and isEnabled()).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithContentDescription("Take photo").performClick()
        compose.waitUntil(15_000) {
            compose.onAllNodesWithContentDescription(LAST_SHOT).fetchSemanticsNodes().isNotEmpty()
        }
    }

    @Test
    fun onlyShotsFromThisSessionAreShown() {
        openCamera().use { camera ->
            assertEquals(Lifecycle.State.RESUMED, camera.state)
            compose.onNodeWithContentDescription(LAST_SHOT).assertDoesNotExist()
            takePhoto()
            compose.onNodeWithContentDescription(LAST_SHOT).performClick()
            compose.onNodeWithText("1 of 1").assertExists()
            assertTrue(keyguard.isDeviceLocked)

            sleepAndWake()
            waitFor("the camera to end") { camera.state == Lifecycle.State.DESTROYED }
        }
        openCamera().use {
            compose.waitUntil(10_000) {
                compose.onAllNodesWithContentDescription("Take photo").fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithContentDescription(LAST_SHOT).assertDoesNotExist()
        }
    }

    @Test
    fun settingsNeedAnUnlock() {
        openCamera().use {
            compose.onNodeWithContentDescription("Settings").performClick()
            Thread.sleep(1_500)
            assertTrue(keyguard.isDeviceLocked)
            assertEquals(0, compose.onAllNodesWithText("Photo format").fetchSemanticsNodes().size)
        }
    }

    @Test
    fun privacyCannotBeWeakened() {
        openCamera().use {
            compose.onNodeWithContentDescription("Privacy: private").performClick()
            compose.onNodeWithText("Standard").performClick()
            Thread.sleep(1_500)
            assertTrue(keyguard.isDeviceLocked)
            compose.onNodeWithContentDescription("Privacy: standard").assertDoesNotExist()
        }
    }

    @Test
    fun theOwnerGetsThroughWithThePin() {
        openCamera().use { camera ->
            compose.onNodeWithContentDescription("Settings").performClick()
            Thread.sleep(1_500)
            assertTrue(keyguard.isDeviceLocked)
            var tries = 0
            waitFor("the unlock", seconds = 25) {
                // A slow emulator may still be drawing the PIN screen, which then misses what is typed.
                if (tries++ % 50 == 0) {
                    shell("input text $PIN")
                    shell("input keyevent KEYCODE_ENTER")
                }
                !keyguard.isDeviceLocked
            }
            compose.waitUntil(10_000) {
                compose.onAllNodesWithText("Photo format").fetchSemanticsNodes().isNotEmpty()
            }
            waitFor("the lock screen camera to end") { camera.state == Lifecycle.State.DESTROYED }
        }
    }

    private companion object {
        const val PIN = "1234"
        const val LAST_SHOT = "Open last photo or video"
    }
}
