// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera

import android.Manifest
import android.graphics.Bitmap
import android.graphics.Color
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
            while (!showsPicture(screen) && System.currentTimeMillis() < deadline) {
                Thread.sleep(250)
                screen = screenshot()
            }
            screen?.let { save(it, "preview.png") }
            assertTrue("The preview area is blank", showsPicture(screen))
        }
    }

    /** Null if Android could not take one, which happens on a busy emulator. */
    private fun screenshot(): Bitmap? =
        InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()
            ?.copy(Bitmap.Config.ARGB_8888, false)

    private fun showsPicture(screen: Bitmap?) = screen != null && shareOfPicture(screen) >= 0.75f

    /** Without a preview the centre is black, apart from any error text and button. */
    private fun shareOfPicture(screen: Bitmap): Float {
        var total = 0
        var lit = 0
        for (x in screen.width / 4 until screen.width * 3 / 4 step 8) {
            for (y in screen.height * 2 / 5 until screen.height * 3 / 5 step 8) {
                total++
                if (screen.getPixel(x, y) != Color.BLACK) lit++
            }
        }
        return lit.toFloat() / total
    }

    private fun save(screen: Bitmap, name: String) {
        val folder = InstrumentationRegistry.getArguments().getString("additionalTestOutputDir") ?: return
        File(folder, name).outputStream().use { screen.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}
