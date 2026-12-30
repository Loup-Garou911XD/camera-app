// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera

import android.Manifest
import android.accessibilityservice.AccessibilityService
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.MediaStore
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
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
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Long, fast use of the whole app, from the button to the files. */
@RunWith(AndroidJUnit4::class)
class SoakTest {
    @get:Rule(order = 0)
    val permission: GrantPermissionRule = GrantPermissionRule.grant(Manifest.permission.CAMERA)

    @get:Rule(order = 1)
    val compose = createEmptyComposeRule()

    private val resolver = ApplicationProvider.getApplicationContext<Context>().contentResolver
    private val before = mutableSetOf<Uri>()

    @Before
    fun setUp() {
        before += photos()
    }

    @After
    fun cleanUp() = (photos() - before).forEach { resolver.delete(it, null, null) }

    /** Without storage permission this lists only the app's own finished photos. */
    private fun photos(): Set<Uri> {
        val images = MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        return resolver.query(images, arrayOf(MediaStore.MediaColumns._ID), null, null, null)?.use {
            buildSet { while (it.moveToNext()) add(ContentUris.withAppendedId(images, it.getLong(0))) }
        }.orEmpty()
    }

    private fun takePhoto() {
        val ready = hasContentDescription("Take photo") and isEnabled()
        compose.waitUntil(15_000) { compose.onAllNodes(ready).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithContentDescription("Take photo").performClick()
    }

    @Test
    fun fiftyPhotosInARowAreAllReadable() {
        ActivityScenario.launch(MainActivity::class.java).use {
            repeat(PHOTOS) { taken ->
                takePhoto()
                compose.waitUntil(15_000) { photos().size > before.size + taken }
            }
            val new = photos() - before
            assertEquals(PHOTOS, new.size)
            for (photo in new) {
                val picture = resolver.openInputStream(photo)!!.use {
                    BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = 8 })
                }
                assertTrue("$photo", picture != null && picture.width > 0)
            }
        }
    }

    @Test
    fun cameraStillWorksAfterRapidSwitching() {
        ActivityScenario.launch(MainActivity::class.java).use {
            val flip = "Switch between front and back camera"
            compose.waitUntil(15_000) {
                compose.onAllNodes(hasContentDescription(flip)).fetchSemanticsNodes().isNotEmpty()
            }
            repeat(20) { compose.onNodeWithContentDescription(flip).performClick() }
            takePhoto()
            compose.waitUntil(15_000) { photos().size == before.size + 1 }
        }
    }

    @Test
    fun cameraWorksInBothScreensWhenItIsOpenedTwice() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        ActivityScenario.launch(MainActivity::class.java).use { first ->
            takePhoto()
            compose.waitUntil(15_000) { photos().size == before.size + 1 }
            first.onActivity {
                it.startActivity(Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA).setPackage(context.packageName))
            }
            compose.waitUntil(15_000) { first.state == Lifecycle.State.CREATED }
            takePhoto()
            compose.waitUntil(15_000) { photos().size == before.size + 2 }

            InstrumentationRegistry.getInstrumentation().uiAutomation
                .performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
            compose.waitUntil(15_000) { first.state == Lifecycle.State.RESUMED }
            takePhoto()
            compose.waitUntil(15_000) { photos().size == before.size + 3 }
        }
    }

    private companion object {
        const val PHOTOS = 50
    }
}
