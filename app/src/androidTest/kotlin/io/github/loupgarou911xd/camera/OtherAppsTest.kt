// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera

import android.Manifest
import android.app.Activity
import android.app.Instrumentation
import android.content.ClipData
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.MediaStore
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.exifinterface.media.ExifInterface
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.rule.GrantPermissionRule
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Other apps asking this one for a photo or video. */
@RunWith(AndroidJUnit4::class)
class OtherAppsTest {
    @get:Rule(order = 0)
    val permission: GrantPermissionRule =
        GrantPermissionRule.grant(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO)

    @get:Rule(order = 1)
    val compose = createEmptyComposeRule()

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val resolver = context.contentResolver
    private val output = Uri.parse("content://io.github.loupgarou911xd.camera.otherapp/photo")
    private val before = mutableSetOf<Uri>()

    @Before
    fun setUp() {
        before += gallery()
        resolver.delete(output, null, null)
    }

    @After
    fun cleanUp() = (gallery() - before).forEach { resolver.delete(it, null, null) }

    /** Without storage permission this lists only the app's own files. */
    private fun gallery() = listOf(
        MediaStore.Images.Media.EXTERNAL_CONTENT_URI, MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
    ).flatMap { collection ->
        resolver.query(collection, arrayOf(MediaStore.MediaColumns._ID), null, null, null)?.use {
            buildList { while (it.moveToNext()) add(ContentUris.withAppendedId(collection, it.getLong(0))) }
        }.orEmpty()
    }.toSet()

    private fun request(
        action: String,
        target: Uri? = null,
        skipSystemCheck: Boolean = false,
    ): ActivityScenario<ComponentActivity> {
        val intent = Intent(action).setPackage(context.packageName)
        if (target != null) intent.putExtra(MediaStore.EXTRA_OUTPUT, target)
        // Android checks the target of a photo request itself, unless the request has clip data.
        if (skipSystemCheck) intent.clipData = ClipData.newPlainText("", "")
        return ActivityScenario.launchActivityForResult(intent)
    }

    /** Closing a scenario whose activity is still finishing itself takes 45 seconds, so this waits first. */
    private fun ActivityScenario<*>.answer(): Instrumentation.ActivityResult {
        val deadline = System.currentTimeMillis() + 10_000
        while (state != Lifecycle.State.DESTROYED) {
            assertTrue("The camera did not close", System.currentTimeMillis() < deadline)
            Thread.sleep(50)
        }
        return result
    }

    private fun press(label: String) {
        compose.waitUntil(15_000) {
            compose.onAllNodes(hasContentDescription(label) and isEnabled()).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithContentDescription(label).performClick()
    }

    private fun waitForReview() = compose.waitUntil(15_000) {
        compose.onAllNodesWithText("Use").fetchSemanticsNodes().isNotEmpty()
    }

    @Test
    fun photoGoesOnlyWhereTheOtherAppAsked() {
        request(MediaStore.ACTION_IMAGE_CAPTURE, output).use { camera ->
            press("Take photo")
            waitForReview()
            compose.onNodeWithText("Use").performClick()
            assertEquals(Activity.RESULT_OK, camera.answer().resultCode)
        }
        val size = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        resolver.openInputStream(output)!!.use { BitmapFactory.decodeStream(it, null, size) }
        assertEquals("image/jpeg", size.outMimeType)
        assertTrue("${size.outWidth}", size.outWidth > 512)
        resolver.openInputStream(output)!!.use {
            assertNull(ExifInterface(it).getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL))
        }
        assertEquals(before, gallery())
    }

    @Test
    fun withoutATargetASmallPictureIsReturned() {
        request(MediaStore.ACTION_IMAGE_CAPTURE).use { camera ->
            press("Take photo")
            waitForReview()
            compose.onNodeWithText("Use").performClick()
            assertEquals(Activity.RESULT_OK, camera.answer().resultCode)
            @Suppress("DEPRECATION")
            val picture = camera.result.resultData.getParcelableExtra<Bitmap>("data")!!
            assertTrue("${picture.width} x ${picture.height}", maxOf(picture.width, picture.height) in 100..512)
        }
        assertEquals(before, gallery())
    }

    @Test
    fun retakeDiscardsThePhoto() {
        request(MediaStore.ACTION_IMAGE_CAPTURE, output).use { camera ->
            press("Take photo")
            waitForReview()
            compose.onNodeWithText("Retake").performClick()
            press("Take photo")
            waitForReview()
            compose.onNodeWithText("Use").performClick()
            assertEquals(Activity.RESULT_OK, camera.answer().resultCode)
        }
    }

    @Test
    fun targetThatCannotBeWrittenIsACancel() {
        request(MediaStore.ACTION_IMAGE_CAPTURE, output.buildUpon().path("refused").build()).use { camera ->
            press("Take photo")
            waitForReview()
            compose.onNodeWithText("Use").performClick()
            assertEquals(Activity.RESULT_CANCELED, camera.answer().resultCode)
        }
    }

    @Test
    fun nonsenseTargetIsACancel() {
        for (target in listOf("content://media/nonsense", "content://nobody.example/1", "file:///sdcard/x.jpg", "")) {
            request(MediaStore.ACTION_IMAGE_CAPTURE, Uri.parse(target), skipSystemCheck = true).use { camera ->
                press("Take photo")
                waitForReview()
                compose.onNodeWithText("Use").performClick()
                assertEquals(target, Activity.RESULT_CANCELED, camera.answer().resultCode)
            }
        }
    }

    @Test
    fun ownPhotosCannotBeOverwrittenForAnotherApp() {
        for (pending in 0..1) {
            val own = resolver.insert(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                ContentValues().apply {
                    put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
                    put(MediaStore.MediaColumns.IS_PENDING, pending)
                },
            )!!
            try {
                resolver.openOutputStream(own)!!.use { it.write(byteArrayOf(1, 2, 3)) }
                request(MediaStore.ACTION_IMAGE_CAPTURE, own, skipSystemCheck = true).use { camera ->
                    press("Take photo")
                    waitForReview()
                    compose.onNodeWithText("Use").performClick()
                    assertEquals("pending $pending", Activity.RESULT_CANCELED, camera.answer().resultCode)
                }
                assertEquals(3, resolver.openInputStream(own)!!.use { it.readBytes().size })
            } finally {
                resolver.delete(own, null, null)
            }
        }
    }

    @Test
    fun chosenFolderIsRecognisedHoweverItIsWritten() {
        val folder = Uri.parse("content://com.example.documents/tree/primary%3APictures")
        val inside = listOf(
            "content://com.example.documents/tree/primary%3APictures/document/primary%3APictures%2Fa.jpg",
            "content://0@com.example.documents/tree/primary%3APictures/document/primary%3APictures%2Fa.jpg",
            "content://com.example.documents/tree/primary%3aPictures/document/primary%3aPictures%2fa.jpg",
            "content://com.example.documents//tree/primary:Pictures/document/primary:Pictures%2Fa.jpg",
        )
        for (target in inside) assertTrue(target, Uri.parse(target).isInside(folder))
        val outside = listOf(
            "content://com.example.documents/tree/primary%3APictures2/document/x",
            "content://com.example.other/tree/primary%3APictures/document/x",
        )
        for (target in outside) assertFalse(target, Uri.parse(target).isInside(folder))
    }

    @Test
    fun goingBackIsACancel() {
        request(MediaStore.ACTION_IMAGE_CAPTURE, output).use { camera ->
            compose.waitUntil(15_000) {
                compose.onAllNodes(hasContentDescription("Take photo")).fetchSemanticsNodes().isNotEmpty()
            }
            compose.onAllNodes(hasText("Video")).fetchSemanticsNodes().let { assertTrue(it.isEmpty()) }
            compose.onNodeWithContentDescription("Settings").assertDoesNotExist()
            camera.onActivity { it.onBackPressedDispatcher.onBackPressed() }
            assertEquals(Activity.RESULT_CANCELED, camera.answer().resultCode)
        }
    }

    @Test
    fun videoCameraRequestStartsInVideoMode() {
        val intent = Intent(MediaStore.INTENT_ACTION_VIDEO_CAMERA).setPackage(context.packageName)
        ActivityScenario.launch<ComponentActivity>(intent).use {
            compose.waitUntil(15_000) {
                compose.onAllNodes(hasContentDescription("Record video")).fetchSemanticsNodes().isNotEmpty()
            }
        }
    }

    @Test
    fun videoIsReturnedByItsAddress() {
        request(MediaStore.ACTION_VIDEO_CAPTURE).use { camera ->
            press("Record video")
            Thread.sleep(2_500)
            press("Stop recording")
            waitForReview()
            assertEquals(before, gallery())
            compose.onNodeWithText("Use").performClick()
            assertEquals(Activity.RESULT_OK, camera.answer().resultCode)
            val clip = camera.result.resultData.data!!
            val reader = MediaMetadataRetriever()
            reader.setDataSource(context, clip)
            assertNotNull(reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO))
            reader.release()
            assertEquals(1, (gallery() - before).size)
        }
    }
}
