// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.feature.scan

import android.graphics.BitmapFactory
import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.nio.ByteBuffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class BarcodeAnalyzerTest {
    private val analyzer = BarcodeAnalyzer()

    /** Reads a sample the way a camera delivers it: brightness only, with unused bytes after each row. */
    private fun read(sample: String, padding: Int = 24): String? {
        val assets = InstrumentationRegistry.getInstrumentation().context.assets
        val picture = assets.open("$sample.png").use { BitmapFactory.decodeStream(it) }
        val stride = picture.width + padding
        // Cameras leave out the padding after the last row.
        val luma = ByteBuffer.allocateDirect(stride * picture.height - padding)
        for (y in 0 until picture.height) {
            for (x in 0 until picture.width) luma.put(y * stride + x, Color.green(picture.getPixel(x, y)).toByte())
        }
        return analyzer.decode(Luma.copyOf(luma, picture.width, picture.height, stride))
    }

    @Test
    fun readsCommonCodes() {
        assertEquals("https://example.org/scan?id=42", read("qr"))
        assertEquals("Data Matrix 42", read("data_matrix"))
        assertEquals("4006381333931", read("ean13"))
    }

    @Test
    fun readsInvertedAndTurnedCodes() {
        assertEquals("https://example.org/scan?id=42", read("qr_inverted"))
        assertEquals("https://example.org/scan?id=42", read("qr_turned"))
    }

    @Test
    fun rowsWithoutPaddingWorkToo() = assertEquals("https://example.org/scan?id=42", read("qr", padding = 0))

    @Test
    fun findsNothingInABlankPicture() = assertNull(read("blank"))
}
