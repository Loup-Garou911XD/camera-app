// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.feature.capture

import android.Manifest
import android.content.Context
import android.graphics.BitmapFactory
import android.graphics.ImageFormat
import android.location.Location
import android.media.ImageReader
import android.os.Handler
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.loupgarou911xd.camera.core.camera.CaptureMode
import io.github.loupgarou911xd.camera.core.camera.PreviewTarget
import io.github.loupgarou911xd.camera.core.camera.QuirkRegistry
import io.github.loupgarou911xd.camera.core.camera.SessionConfig
import io.github.loupgarou911xd.camera.core.camera.StillRequest
import io.github.loupgarou911xd.camera.core.camera.camera2.Camera2Engine
import io.github.loupgarou911xd.camera.core.media.AndroidDngWriter
import io.github.loupgarou911xd.camera.core.media.CameraRaw
import io.github.loupgarou911xd.camera.core.media.PhotoMetadata
import io.github.loupgarou911xd.camera.core.settings.PrivacyLevel
import io.github.loupgarou911xd.camera.core.settings.RawChoice
import io.github.loupgarou911xd.camera.core.settings.StillFormat
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.time.Instant
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Lives here because only this module has both the camera and the files. */
@RunWith(AndroidJUnit4::class)
class DngWriterTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val scope = CoroutineScope(Dispatchers.Default)
    private val readers = mutableListOf<ImageReader>()
    private val writer = AndroidDngWriter()
    private val metadata = PhotoMetadata(
        iso = 100, null, null, null, Instant.EPOCH,
        location = Location("test").apply { latitude = 12.5; longitude = -45.25; time = 1_000_000_000_000 },
    )
    private lateinit var engine: Camera2Engine

    @Before
    fun setUp() {
        InstrumentationRegistry.getInstrumentation().uiAutomation
            .grantRuntimePermission(context.packageName, Manifest.permission.CAMERA)
        engine = Camera2Engine(context, QuirkRegistry.Default)
        scope.launch {
            engine.previewSize.collect { size ->
                if (size == null) return@collect
                val reader = ImageReader.newInstance(size.width, size.height, ImageFormat.PRIVATE, 3)
                reader.setOnImageAvailableListener({ it.acquireLatestImage()?.close() }, Handler(Looper.getMainLooper()))
                readers += reader
                engine.attachPreview(PreviewTarget(reader.surface, size))
            }
        }
    }

    @After
    fun tearDown() {
        runBlocking { engine.close() }
        engine.release()
        scope.cancel()
        readers.forEach { it.close() }
    }

    private fun withRaw(test: suspend (CameraRaw) -> Unit) = runBlocking {
        val lens = withTimeout(5_000) { engine.lenses.first { it.isNotEmpty() } }.firstOrNull { it.rawSize != null }
        assumeTrue("No lens with RAW", lens != null)
        engine.open(SessionConfig(lens!!.id, CaptureMode.PRO, StillFormat.JPEG, video = null, raw = RawChoice.ONLY))
        engine.capture(StillRequest(0)).use { frame ->
            val raw = frame.raw!!
            test(CameraRaw(raw.image, raw.characteristics, raw.result, onClose = raw::close))
        }
    }

    /** The tags of the only directory in the file with the bytes of their values. Shares no code with the app. */
    private fun tagsOf(file: ByteArray): Map<Int, ByteArray> {
        val order = if (file[0] == 'I'.code.toByte()) ByteOrder.LITTLE_ENDIAN else ByteOrder.BIG_ENDIAN
        val buffer = ByteBuffer.wrap(file).order(order)
        val start = buffer.getInt(4)
        val count = buffer.getShort(start).toInt()
        assertEquals("Further directories", 0, buffer.getInt(start + 2 + count * 12))
        return (0 until count).map { start + 2 + it * 12 }.associate { at ->
            val unit = intArrayOf(1, 1, 2, 4, 8, 1, 1, 2, 4, 8, 4, 8, 4)[buffer.getShort(at + 2) - 1]
            val size = unit * buffer.getInt(at + 4)
            val from = if (size <= 4) at + 8 else buffer.getInt(at + 8)
            (buffer.getShort(at).toInt() and 0xFFFF) to file.copyOfRange(from, from + size)
        }
    }

    @Test
    fun aPrivateFileHasOnlyListedTags() = withRaw { raw ->
        val tags = tagsOf(writer.write(raw, 90, PrivacyLevel.PRIVATE, metadata = null))
        assertEquals("Tags that are not listed", emptySet<Int>(), tags.keys - ALLOWED)
        for (tag in listOf(MAKE, MODEL)) assertArrayEquals(ByteArray(1), tags[tag] ?: ByteArray(1))
        assertTrue("Colour matrix", 50721 in tags)
        assertEquals("Turned by 90 degrees", 6, tags.getValue(274).sum())
    }

    @Test
    fun aStandardFileKeepsItsDetails() = withRaw { raw ->
        val file = writer.write(raw, 0, PrivacyLevel.STANDARD, metadata)
        val tags = tagsOf(file)
        assertTrue("Date in ${tags.keys}", DATE in tags)
        assertTrue("Place in ${tags.keys}", GPS in tags)
        assertTrue("Model in ${tags.keys}", tags.getValue(MODEL).size > 1)
        assertTrue("Place", GPS !in tagsOf(writer.write(raw, 0, PrivacyLevel.STANDARD, metadata.copy(location = null))))
    }

    @Test
    fun aPrivateFileCanStillBeDeveloped() = withRaw { raw ->
        val standard = writer.write(raw, 0, PrivacyLevel.STANDARD, metadata = null)
        val private = writer.write(raw, 0, PrivacyLevel.PRIVATE, metadata = null)
        val options = BitmapFactory.Options().apply { inSampleSize = 8 }
        val expected = BitmapFactory.decodeByteArray(standard, 0, standard.size, options)
        assumeTrue("This phone cannot develop DNG files", expected != null)
        assertTrue("Developed differently", expected.sameAs(BitmapFactory.decodeByteArray(private, 0, private.size, options)))
    }

    private companion object {
        const val MAKE = 271
        const val MODEL = 272
        const val DATE = 306
        const val GPS = 34853

        val ALLOWED = setOf(
            254, 256, 257, 258, 259, 262, MAKE, MODEL, 273, 274, 277, 278, 279, 282, 283, 284, 296, 33421, 33422, 37398,
            50706, 50707, 50708, 50710, 50711, 50713, 50714, 50717, 50718, 50719, 50720, 50721, 50722, 50723, 50724,
            50728, 50730, 50778, 50779, 50829, 50964, 50965, 51008, 51009, 51041, 51110,
        )
    }
}
