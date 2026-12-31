// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.feature.capture

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.loupgarou911xd.camera.core.media.AndroidImageEncoder
import io.github.loupgarou911xd.camera.core.media.PhotoSource
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.math.cos
import kotlin.math.sin
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Stacks shots of a drawn sky that turns, which no test camera can show. */
@RunWith(AndroidJUnit4::class)
class StarTrailsPictureTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val folder = File(context.cacheDir, "trail-picture-test")
    private val trails = StackedTrails(AndroidImageEncoder(context), folder)

    @After
    fun tearDown() {
        folder.deleteRecursively()
    }

    /** During one exposure each star moves on by [STEP] degrees, except for a gap as long as on a real phone. */
    private fun shot(number: Int): PhotoSource.Jpeg {
        val picture = Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888)
        val star = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.STROKE
            strokeWidth = 4f
        }
        Canvas(picture).run {
            drawColor(SKY)
            for ((radius, angle) in STARS) {
                val box = RectF(POLE_X - radius, POLE_Y - radius, POLE_X + radius, POLE_Y + radius)
                drawArc(box, angle + number * STEP, STEP * (1 - GAP), false, star)
            }
            drawRect(0f, GROUND_Y, WIDTH.toFloat(), HEIGHT.toFloat(), Paint().apply { color = GROUND })
        }
        val file = ByteArrayOutputStream().also { picture.compress(Bitmap.CompressFormat.JPEG, 95, it) }
        picture.recycle()
        return PhotoSource.Jpeg(file.toByteArray())
    }

    private fun Bitmap.brightness(x: Int, y: Int) = Color.green(getPixel(x, y))

    @Test
    fun aTurningSkyBecomesUnbrokenArcsOverAStillGround() = runBlocking {
        val stack = trails.begin()
        repeat(SHOTS) { stack.add(shot(it), rotation = 0, mirrored = false) }
        val picture = (stack.take() as PhotoSource.Picture).bitmap
        for ((radius, start) in STARS) {
            for (tenth in 5 until SHOTS * (STEP * 10).toInt() - 5) {
                val angle = Math.toRadians(start + tenth / 10.0)
                val x = (POLE_X + radius * cos(angle)).toInt()
                val y = (POLE_Y + radius * sin(angle)).toInt()
                if (x !in 2 until WIDTH - 2 || y !in 2 until GROUND_Y.toInt() - 4) continue
                val brightest = (-1..1).maxOf { dx -> (-1..1).maxOf { dy -> picture.brightness(x + dx, y + dy) } }
                assertTrue("The trail at $radius breaks at ${tenth / 10.0} degrees: $brightest", brightest > 150)
            }
        }
        // Neither the sky nor the ground may get brighter with every shot.
        val once = BitmapFactory.decodeByteArray(shot(0).bytes, 0, shot(0).bytes.size)
        for ((x, y) in listOf(20 to 20, WIDTH - 20 to 20, 100 to HEIGHT - 30, WIDTH / 2 to HEIGHT - 60)) {
            val difference = picture.brightness(x, y) - once.brightness(x, y)
            assertTrue("$x, $y changed by $difference", difference in -6..6)
        }
        stack.discard()
    }

    private companion object {
        const val WIDTH = 1_600
        const val HEIGHT = 1_200
        const val POLE_X = 700f
        const val POLE_Y = 500f
        const val GROUND_Y = 1_000f
        const val SHOTS = 60

        /** The sky turns a quarter of a degree a minute, so this is a shot of 2 minutes. It keeps the test short. */
        const val STEP = 0.5f

        /** 0.07 s between shots of 10 s, as measured on the OnePlus 10R. */
        const val GAP = 0.007f
        val SKY = Color.rgb(8, 10, 22)
        val GROUND = Color.rgb(30, 34, 28)

        /** Not close to the pole, where a star moves by less than a pixel in one shot. */
        val STARS = (1..26).map { 170f + 25 * it + (it * 37 % 17) to (it * 137 % 360).toFloat() }
    }
}
