// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.core.imaging

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.nio.ByteBuffer
import kotlin.system.measureTimeMillis
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Not a check but a measurement: run by name with `-e mergeShots 12`, and read the log. */
@RunWith(AndroidJUnit4::class)
class MergeSpeedTest {
    /** Structure and noise, moved by a few pixels from shot to shot. Colour is interleaved as on real phones. */
    private fun shot(number: Int): YuvPicture {
        val y = ByteBuffer.allocateDirect(WIDTH * HEIGHT)
        val uv = ByteBuffer.allocateDirect(WIDTH * HEIGHT / 2)
        var random = 12_345 + number * 7_919
        val row = ByteArray(WIDTH)
        for (line in 0 until HEIGHT) {
            for (x in 0 until WIDTH) {
                random = random * 1_103_515_245 + 12_345
                val structure = ((x + number * 3) / 24 xor (line + number * 2) / 24) and 3
                row[x] = (40 + structure * 30 + (random ushr 28)).toByte()
            }
            y.put(row)
            if (line % 2 == 0) uv.put(row)
        }
        val v = uv.duplicate().apply { position(1) }.slice()
        return YuvPicture(WIDTH, HEIGHT, y, WIDTH, uv, v, WIDTH, 2)
    }

    @Test
    fun measure() = runBlocking {
        val count = InstrumentationRegistry.getArguments().getString("mergeShots")?.toInt()
        assumeTrue("Only on request", count != null)
        val shots = List(4) { shot(it) }
        repeat(3) { round ->
            val times = LongArray(3)
            val total = measureTimeMillis {
                lateinit var base: Pyramid
                times[0] += measureTimeMillis { base = Pyramid.of(shots[0]) }
                val merger = Merger(shots[0], base.levels[0])
                var pyramid: Pyramid? = null
                times[2] += measureTimeMillis { merger.start() }
                for (i in 1 until count!!) {
                    val other = shots[i % shots.size]
                    lateinit var shifts: TileShifts
                    times[0] += measureTimeMillis { pyramid = Pyramid.of(other, unused = pyramid) }
                    times[1] += measureTimeMillis { shifts = Aligner.align(base, pyramid!!) }
                    times[2] += measureTimeMillis { merger.add(other, pyramid!!.levels[0], shifts) }
                }
            }
            val memory = Runtime.getRuntime().run { totalMemory() - freeMemory() } / 1_000_000
            Log.i("MergeSpeed", "round $round: $count shots in $total ms: pyramids ${times[0]}, aligning ${times[1]}, merging ${times[2]}, heap $memory MB")
        }
    }

    private companion object {
        const val WIDTH = 4_096
        const val HEIGHT = 3_072
    }
}
