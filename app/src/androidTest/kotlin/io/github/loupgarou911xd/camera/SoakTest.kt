// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera

import android.Manifest
import android.accessibilityservice.AccessibilityService
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.net.Uri
import android.os.SystemClock
import android.provider.MediaStore
import android.util.Log
import android.view.KeyEvent
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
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
import io.github.loupgarou911xd.camera.core.camera.QuirkRegistry
import io.github.loupgarou911xd.camera.core.camera.camera2.Camera2Engine
import io.github.loupgarou911xd.camera.core.camera.focalPixels
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sqrt
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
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

    private fun tap(name: String) {
        val target = hasText(name) or hasContentDescription(name)
        compose.waitUntil("$name can be tapped", 10_000) { compose.onAllNodes(target and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(target).performClick()
    }

    private fun typeOf(photo: Uri) = resolver.getType(photo)

    @Test
    fun twentyRawAndPhotoShotsInARowAreAllSaved() {
        ActivityScenario.launch(MainActivity::class.java).use {
            compose.waitUntil(15_000) { compose.onAllNodes(hasText("Photo")).fetchSemanticsNodes().isNotEmpty() }
            val hasPro = compose.onAllNodes(hasText("Pro")).fetchSemanticsNodes().isNotEmpty()
            assumeTrue("No manual control", hasPro)
            tap("Pro")
            tap("Manual controls")
            compose.waitForIdle()
            assumeTrue("No RAW", compose.onAllNodes(hasText("RAW and photo")).fetchSemanticsNodes().isNotEmpty())
            tap("Live aids: off")
            tap("Histogram")
            InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            tap("RAW and photo")
            try {
                compose.waitForIdle()
                if (compose.onAllNodes(hasText("Close")).fetchSemanticsNodes().isNotEmpty()) tap("Close")
                repeat(RAW_SHOTS) { taken ->
                    takePhoto()
                    compose.waitUntil(30_000) { photos().size >= before.size + 2 * (taken + 1) }
                }
                val new = photos() - before
                assertEquals(RAW_SHOTS, new.count { typeOf(it) == "image/jpeg" })
                assertEquals(RAW_SHOTS, new.count { typeOf(it) == "image/x-adobe-dng" })
            } finally {
                // Other tests expect the settings as they were.
                tap("Photo only")
                tap("Live aids: histogram")
                tap("Histogram")
            }
        }
    }

    /** Chooses when shots are merged. The button also tells the current choice. */
    private fun chooseMerging(name: String) {
        val button = hasContentDescription("Night and HDR", substring = true) and isEnabled()
        compose.waitUntil("The button can be tapped", 10_000) { compose.onAllNodes(button).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(button).performClick()
        tap(name)
    }

    @Test
    fun twentyNightPhotosInARowAreAllReadable() = twentyInARow("Night", "will be a night photo")

    @Test
    fun twentyHdrPhotosInARowAreAllReadable() = twentyInARow("HDR", "will be an HDR photo")

    private fun twentyInARow(choice: String, announced: String) {
        ActivityScenario.launch(MainActivity::class.java).use {
            val button = hasContentDescription("Night and HDR", substring = true)
            compose.waitUntil(15_000) { compose.onAllNodes(hasContentDescription("Take photo") and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
            assumeTrue("Nothing can be merged", compose.onAllNodes(button).fetchSemanticsNodes().isNotEmpty())
            chooseMerging(choice)
            try {
                val lit = hasContentDescription(announced, substring = true)
                compose.waitUntil(15_000) { compose.onAllNodes(lit).fetchSemanticsNodes().isNotEmpty() }
                repeat(MERGED_PHOTOS) { taken ->
                    takePhoto()
                    compose.waitUntil(30_000) { photos().size > before.size + taken }
                }
                val new = photos() - before
                assertEquals(MERGED_PHOTOS, new.size)
                for (photo in new) {
                    val picture = resolver.openInputStream(photo)!!.use {
                        BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = 8 })
                    }
                    assertTrue("$photo", picture != null && picture.width > 0)
                }
            } finally {
                // Other tests expect the settings as they were.
                chooseMerging("Auto")
            }
        }
    }

    /**
     * Somebody holds the phone upright and has to turn it to and fro by 150 degrees for a quarter of an hour, in about
     * 30 seconds each time, and rest for 8 seconds at both ends. At first joining is slow. Who turns in 20 seconds then
     * has to heed "Slower", which a script does not. It runs only by name with `-e turns 10`. The log shows how long
     * saving takes, which is at most 5 seconds after the last shot.
     */
    @Test
    fun tenPanoramasInARowAreAllReadable() {
        val turns = InstrumentationRegistry.getArguments().getString("turns")?.toInt()
        assumeTrue("Only with the argument turns", turns != null)
        val pixelsPerDegree = pixelsPerDegree()
        ActivityScenario.launch(MainActivity::class.java).use {
            tap("Panorama")
            val times = mutableListOf<Long>()
            repeat(turns!!) { taken ->
                waitForRestAfterATurn()
                tap("Start panorama")
                val isOver = hasText("Joining the photos") or hasText("ends early", substring = true)
                // The last photo was exposed a quarter of a second before the turn ends. Counted from the last look at the
                // screen, the time reads low by 300 ms at most.
                var lastShot = 0L
                compose.waitUntil("Turn $taken ends", 60_000) {
                    lastShot = SystemClock.elapsedRealtime()
                    // Looking all the time would slow down the joining.
                    SystemClock.sleep(200)
                    compose.onAllNodes(isOver).fetchSemanticsNodes().isNotEmpty()
                }
                compose.waitUntil("Panorama $taken is saved", 30_000) { photos().size > before.size + taken }
                times += SystemClock.elapsedRealtime() - lastShot
                compose.onNode(hasText("ends early", substring = true)).assertDoesNotExist()
            }
            Log.i("SoakTest", "saved after $times ms")
            assertTrue("Saved after $times ms", times.all { it + 300 <= 5_000 })
            val new = photos() - before
            assertEquals(turns, new.size)
            for (photo in new) {
                val picture = resolver.openInputStream(photo)!!.use {
                    BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = 8 })
                }
                assertTrue("$photo", picture != null)
                // Lost height would hide a turn that ended early in the proportions, so the width alone counts.
                val degrees = picture!!.width * 8 / pixelsPerDegree
                val size = "about ${picture.width * 8} by ${picture.height * 8}"
                assertTrue("$size: $degrees degrees, or halved for lack of memory", degrees in 160.0..200.0)
            }
        }
    }

    /**
     * How wide a degree is in the panorama of the first lens that can turn, held upright. Panoramas have at most 24
     * megapixels, so the half circle of a large photo is made smaller.
     */
    private fun pixelsPerDegree(): Double {
        val engine = Camera2Engine(ApplicationProvider.getApplicationContext(), QuirkRegistry.Default)
        val lens = try {
            runBlocking { withTimeout(10_000) { engine.lenses.first { it.isNotEmpty() } } }.first { it.canTurn }
        } finally {
            engine.release()
        }
        val size = lens.turnSize!!
        val focal = lens.focalPixels(size).toDouble()
        val upwards = maxOf(size.width, size.height) / focal
        return Math.toRadians(minOf(focal, sqrt(24_000_000 / (PI * upwards))))
    }

    /** Returns a second after the phone has come to rest, so that there is time for a press before the next turn. */
    private fun waitForRestAfterATurn() {
        val sensors = ApplicationProvider.getApplicationContext<Context>().getSystemService(SensorManager::class.java)
        val rested = CountDownLatch(1)
        val listener = object : SensorEventListener {
            private var last: FloatArray? = null
            private var hasMoved = false
            private var since = 0L

            override fun onSensorChanged(event: SensorEvent) {
                val before = last
                // About half a degree.
                val isStill = before != null && (0..2).all { abs(event.values[it] - before[it]) < 0.004f }
                if (!isStill) {
                    hasMoved = hasMoved || before != null
                    last = event.values.clone()
                    since = event.timestamp
                }
                if (hasMoved && event.timestamp - since > 1_000_000_000) rested.countDown()
            }

            override fun onAccuracyChanged(sensor: Sensor, accuracy: Int) = Unit
        }
        sensors.registerListener(listener, sensors.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR), SensorManager.SENSOR_DELAY_GAME)
        try {
            assertTrue("Nobody turns the phone", rested.await(90, TimeUnit.SECONDS))
        } finally {
            sensors.unregisterListener(listener)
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
        const val RAW_SHOTS = 20
        const val MERGED_PHOTOS = 20
    }
}
