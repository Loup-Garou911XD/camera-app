// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.core.camera

import android.graphics.ImageFormat
import android.media.ImageReader
import android.media.ImageWriter
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.Future
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ImageDataTest {
    /** As when a photo is described and joined at the same time. Android fails if both look at a new image at once. */
    @Test
    fun aPhotoCanBeReadFromTwoPlacesAtOnce() {
        val reader = ImageReader.newInstance(1856, 1392, ImageFormat.YUV_420_888, 2)
        val writer = ImageWriter.newInstance(reader.surface, 2, ImageFormat.YUV_420_888)
        val threads = Executors.newFixedThreadPool(2)
        try {
            repeat(200) { round ->
                writer.queueInputImage(writer.dequeueInputImage())
                var image = reader.acquireNextImage()
                while (image == null) {
                    Thread.sleep(1)
                    image = reader.acquireNextImage()
                }
                val photo = ImageData.Yuv(image, image::close)
                val together = CyclicBarrier(2)
                val readers = List(2) {
                    threads.submit<Int> {
                        together.await()
                        photo.planes.sumOf { it.buffer.get(0).toInt() }
                    }
                }
                assertEquals("Image $round", 1, readers.map(Future<Int>::get).toSet().size)
                photo.close()
            }
        } finally {
            threads.shutdown()
            writer.close()
            reader.close()
        }
    }
}
