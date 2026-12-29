// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera

import android.Manifest
import android.graphics.Bitmap
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AppLaunchTest {
    @get:Rule
    val permission: GrantPermissionRule = GrantPermissionRule.grant(Manifest.permission.CAMERA)

    @Test
    fun launchShowsALivePreview() {
        ActivityScenario.launch(MainActivity::class.java).use {
            val deadline = System.currentTimeMillis() + 10_000
            var screen = screenshot()
            while (coloursNearCentre(screen) < 10 && System.currentTimeMillis() < deadline) {
                Thread.sleep(250)
                screen = screenshot()
            }
            save(screen, "preview.png")
            assertTrue("The preview area is blank", coloursNearCentre(screen) >= 10)
        }
    }

    private fun screenshot(): Bitmap =
        InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()
            .copy(Bitmap.Config.ARGB_8888, false)

    /** A blank or failed preview has almost no distinct colours; a camera picture has many. */
    private fun coloursNearCentre(screen: Bitmap): Int {
        val colours = mutableSetOf<Int>()
        for (x in screen.width / 4 until screen.width * 3 / 4 step 8) {
            for (y in screen.height * 2 / 5 until screen.height * 3 / 5 step 8) colours += screen.getPixel(x, y)
        }
        return colours.size
    }

    private fun save(screen: Bitmap, name: String) {
        val folder = InstrumentationRegistry.getArguments().getString("additionalTestOutputDir") ?: return
        File(folder, name).outputStream().use { screen.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}
