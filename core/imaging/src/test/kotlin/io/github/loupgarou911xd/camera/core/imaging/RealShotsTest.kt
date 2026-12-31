// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.core.imaging

import java.awt.image.BufferedImage
import java.io.File
import java.nio.ByteBuffer
import java.util.Properties
import javax.imageio.ImageIO
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Merges the shots that `RecordShotsTest` recorded on a phone, to look at the result. Runs only with the folder of
 * one series in the environment variable `NIGHT_SHOTS`, where it leaves `single.png` and `merged.png`.
 */
class RealShotsTest {
    @Test
    fun mergeRecordedShots() = runBlocking {
        val folder = System.getenv("NIGHT_SHOTS")?.let(::File)
        assumeTrue("Only on request", folder != null)
        val about = Properties().apply { File(folder, "about.txt").reader().use(::load) }
        val width = about.getProperty("width").toInt()
        val height = about.getProperty("height").toInt()
        val gain = about.getProperty("gain").toFloat()
        val mostGain = about.getProperty("mostGain")?.toFloat() ?: gain
        val curve = ToneCurve.gamma(2.2f)
        val files = folder!!.listFiles { file -> file.extension == "yuv" }!!.sorted()

        fun picture(file: File): YuvPicture {
            val bytes = ByteBuffer.wrap(file.readBytes())
            val pixels = width * height
            fun part(from: Int, size: Int) = bytes.duplicate().apply { position(from).limit(from + size) }.slice()
            return YuvPicture(
                width, height, part(0, pixels), width, part(pixels, pixels / 4), part(pixels * 5 / 4, pixels / 4), width / 2, 1,
            )
        }

        fun save(merged: MergedPicture, name: String) {
            val suitable = suitableGain(merged, curve, gain, mostGain)
            println("$name is brightened $suitable times")
            val brightness = Brightness(merged, curve, suitable)
            val image = BufferedImage(width, height, BufferedImage.TYPE_INT_RGB)
            val row = IntArray(width)
            for (y in 0 until height) {
                brightness.row(y, row)
                image.setRGB(0, y, width, 1, row, 0, width)
            }
            ImageIO.write(image, "png", File(folder, name))
        }

        // The first three decide which one the others are laid over, as in the app.
        val first = files.take(3).map(::picture).map { it to Pyramid.of(it) }
        val base = first.maxBy { sharpness(it.second) }
        save(Merger(base.first, base.second).finish(), "single.png")
        val merger = Merger(base.first, base.second)
        for (shot in first) if (shot !== base) merger.add(shot.first, shot.second)
        for (file in files.drop(3)) picture(file).let { merger.add(it, Pyramid.of(it)) }
        val merged = merger.finish()
        save(merged, "merged.png")
        println("${files.size} shots merged; on average ${merged.support.average()} count at each place")
    }
}
