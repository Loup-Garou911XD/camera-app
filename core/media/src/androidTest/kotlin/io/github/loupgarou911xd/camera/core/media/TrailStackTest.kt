// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.core.media

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TrailStackTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val folder = File(context.cacheDir, "trails-${UUID.randomUUID()}")

    @After
    fun tearDown() {
        folder.deleteRecursively()
    }

    private fun shot(vararg pixels: Int): Bitmap =
        Bitmap.createBitmap(pixels.size, 1, Bitmap.Config.ARGB_8888).apply {
            setPixels(pixels, 0, pixels.size, 0, 0, pixels.size, 1)
        }

    private fun Bitmap.pixels() = IntArray(width * height).also { getPixels(it, 0, width, 0, 0, width, height) }

    private val first = intArrayOf(Color.rgb(200, 10, 0), Color.rgb(1, 2, 3), Color.BLACK)
    private val second = intArrayOf(Color.rgb(100, 20, 5), Color.rgb(3, 2, 1), Color.rgb(0, 0, 255))
    private val third = intArrayOf(Color.rgb(50, 15, 90), Color.rgb(2, 9, 2), Color.BLACK)
    private val brightest = intArrayOf(Color.rgb(200, 20, 90), Color.rgb(3, 9, 3), Color.rgb(0, 0, 255))

    @Test
    fun everyPixelKeepsItsBrightestValueWhateverTheOrder() {
        for (order in listOf(listOf(first, second, third), listOf(third, first, second), listOf(second, third, first))) {
            val stack = TrailStack(folder)
            order.forEach { stack.add(shot(*it)) }
            assertArrayEquals(brightest, stack.picture!!.pixels())
        }
    }

    @Test
    fun aPictureThatCannotBeChangedIsCopied() {
        val stack = TrailStack(folder)
        val fixed = shot(*first).copy(Bitmap.Config.ARGB_8888, false)
        stack.add(fixed)
        stack.add(shot(*second))
        stack.add(shot(*third))
        assertTrue(fixed.isRecycled)
        assertArrayEquals(brightest, stack.picture!!.pixels())
    }

    @Test
    fun noMoreThanTwoFullPicturesAreInMemory() {
        val stack = TrailStack(folder)
        val shots = List(5) { shot(*first) }
        shots.forEachIndexed { index, shot ->
            stack.add(shot)
            // Only the result is left, so there is room for the next shot.
            assertEquals(1, shots.take(index + 1).count { !it.isRecycled })
        }
        assertFalse(stack.picture!!.isRecycled)
    }

    @Test
    fun theCopyIsLosslessAndFollowsTheSeries() = runBlocking {
        val stack = TrailStack(folder)
        stack.add(shot(*first))
        stack.keep()
        assertArrayEquals(first, TrailStack.leftover(folder)!!.picture()!!.pixels())
        stack.add(shot(*second))
        stack.add(shot(*third))
        stack.keep()
        assertArrayEquals(brightest, TrailStack.leftover(folder)!!.picture()!!.pixels())
        assertEquals("Only one file is kept", 1, folder.list()!!.size)
    }

    @Test
    fun aFailedCopyLeavesTheOldOne() = runBlocking {
        val stack = TrailStack(folder)
        stack.add(shot(*first))
        stack.keep()
        stack.add(shot(*second))
        stack.picture!!.recycle()
        assertTrue(runCatching { stack.keep() }.isFailure)
        assertArrayEquals(first, TrailStack.leftover(folder)!!.picture()!!.pixels())
        assertEquals(1, folder.list()!!.size)
    }

    @Test
    fun aHalfWrittenCopyIsIgnored() = runBlocking {
        assertNull(TrailStack.leftover(folder))
        val stack = TrailStack(folder)
        stack.add(shot(*first))
        stack.keep()
        val whole = folder.listFiles()!!.single()
        File(folder, "half.part").writeBytes(whole.readBytes().copyOf(20))
        whole.delete()
        assertNull(TrailStack.leftover(folder))
    }

    @Test
    fun anUnreadableCopyGivesNoPicture() = runBlocking {
        val stack = TrailStack(folder)
        stack.add(shot(*first))
        stack.keep()
        folder.listFiles()!!.single().writeBytes(ByteArray(20))
        assertNull(TrailStack.leftover(folder)!!.picture())
    }

    @Test
    fun discardingRemovesOnlyItsOwnCopy() = runBlocking {
        val old = TrailStack(folder)
        old.add(shot(*first))
        old.keep()
        val new = TrailStack(folder)
        new.add(shot(*second))
        new.keep()
        new.discard()
        assertNull(new.picture)
        val leftover = TrailStack.leftover(folder)
        assertNotNull(leftover)
        assertArrayEquals(first, leftover!!.picture()!!.pixels())
        leftover.discard()
        assertNull(TrailStack.leftover(folder))
    }

    @Test
    fun theFinishedPictureBelongsToWhoeverTookIt() = runBlocking {
        val stack = TrailStack(folder)
        stack.add(shot(*first))
        stack.keep()
        val taken = stack.take()!!
        assertNull(stack.picture)
        assertFalse(taken.isRecycled)
        assertNotNull("The copy stays until the photo is saved", TrailStack.leftover(folder))
        stack.discard()
        assertFalse(taken.isRecycled)
        assertNull(TrailStack.leftover(folder))
    }
}
