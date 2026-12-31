// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.core.imaging

import java.awt.image.BufferedImage
import java.io.File
import java.nio.ByteBuffer
import java.util.Random
import javax.imageio.ImageIO
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Joins real photos of a turn of 360 degrees. Runs only with their folder in the environment variable `TURN_PHOTOS`,
 * their focal length in pixels in `TURN_FOCAL`, and in `TURN_PICTURE` the path of a picture, next to which the results
 * go. The folder has the photos and `angles.csv` with the lines `file,yaw,pitch,roll`, in degrees and in the order of
 * the turn, for the photos as one sees them. The files are as the sensor stores them: with the phone upright, their
 * upper edge is at the right.
 */
class RealTurnTest {
    private class Photo(val picture: YuvPicture, val attitude: Attitude)

    private fun read(file: File): YuvPicture {
        val image = ImageIO.read(file)
        val width = image.width
        val height = image.height
        val rgb = image.getRGB(0, 0, width, height, null, 0, width)
        val luma = ByteArray(width * height) { i ->
            val c = rgb[i]
            (0.299 * (c shr 16 and 0xFF) + 0.587 * (c shr 8 and 0xFF) + 0.114 * (c and 0xFF)).roundToInt().toByte()
        }
        fun colour(red: Double, green: Double, blue: Double) = ByteArray(width / 2 * (height / 2)) { i ->
            val at = i / (width / 2) * 2 * width + i % (width / 2) * 2
            val sum = listOf(at, at + 1, at + width, at + width + 1).sumOf { p ->
                red * (rgb[p] shr 16 and 0xFF) + green * (rgb[p] shr 8 and 0xFF) + blue * (rgb[p] and 0xFF)
            }
            (128 + sum / 4).roundToInt().coerceIn(0, 255).toByte()
        }
        val u = colour(-0.169, -0.331, 0.5)
        val v = colour(0.5, -0.419, -0.081)
        return YuvPicture(width, height, ByteBuffer.wrap(luma), width, ByteBuffer.wrap(u), ByteBuffer.wrap(v), width / 2, 1)
    }

    private fun save(picture: JoinedPicture, file: File) {
        val image = BufferedImage(picture.width, picture.height, BufferedImage.TYPE_INT_RGB)
        val row = IntArray(picture.width)
        for (y in 0 until picture.height) {
            picture.row(y, row)
            image.setRGB(0, y, picture.width, 1, row, 0, picture.width)
        }
        ImageIO.write(image, "png", file)
    }

    @Test
    fun joinRealPhotos() {
        val folder = System.getenv("TURN_PHOTOS")?.let(::File)
        assumeTrue("Only on request", folder != null)
        val focal = System.getenv("TURN_FOCAL").toFloat()
        val out = File(System.getenv("TURN_PICTURE")).absoluteFile
        val photos = File(folder, "angles.csv").readLines().drop(1).filter { it.isNotBlank() }.map { line ->
            val (name, yaw, pitch, roll) = line.split(",")
            Photo(read(File(folder, name)), Attitude.of(yaw.toFloat(), pitch.toFloat(), roll.toFloat()).leaned(90f))
        }
        for (most in listOf(0f, 1f, 2f)) for (start in listOf(0, photos.size / 2)) for (direction in listOf(1, -1)) {
            val turn = photos.indices.map { photos[(start + direction * it).mod(photos.size)] }
            val random = Random(start + direction + 10L)
            fun off() = (random.nextFloat() * 2 - 1) * most
            val lens = if (most == 0f) 1f else if (direction > 0) 1.03f else 0.97f
            val panorama = Panorama(focal * lens, turn[0].picture.width, turn[0].picture.height)
            val name = "${if (direction > 0) "right" else "left"}-from-$start-off-by-${most.toInt()}"
            val joined = turn.takeWhile { photo ->
                val a = photo.attitude
                runBlocking { panorama.add(photo.picture, Attitude.of(a.yaw + off(), a.pitch + off(), a.roll + off())) }
            }
            // The noted angles are a little wrong as well, and a lens that bends lines looks a little longer or shorter.
            val apart = (1 until joined.size).maxOf { i ->
                val found = panorama.found
                val turned = turnBetween(joined[i - 1].attitude.yaw, joined[i].attitude.yaw)
                abs(turnBetween(found[i - 1].yaw, found[i].yaw) - turned)
            }
            println("$name: ${joined.size} photos, ${panorama.degrees} degrees, lens ${panorama.focalFound / focal}, turns off by up to $apart")
            save(runBlocking { panorama.finish() }, File(out.parentFile, "${out.nameWithoutExtension}-$name.png"))
            // Up to 180 degrees fit.
            assertTrue("$name ends after ${panorama.degrees} degrees", panorama.degrees > 165)
            assertTrue("$name is off by $apart degrees", apart < 2)
        }
    }
}
