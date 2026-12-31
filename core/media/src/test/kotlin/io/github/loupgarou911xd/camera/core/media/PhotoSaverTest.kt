// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.core.media

import android.os.ParcelFileDescriptor
import io.github.loupgarou911xd.camera.core.settings.PrivacyLevel
import io.github.loupgarou911xd.camera.core.settings.StillFormat
import java.io.IOException
import java.nio.ByteBuffer
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PhotoSaverTest {
    private class FakeStorage : MediaStorage {
        val published = mutableMapOf<String, ByteArray>()
        var discarded = 0
        var writeError: IOException? = null

        override suspend fun create(name: String, mime: String, folderUri: String?) = object : PendingMedia {
            private var content = ByteArray(0)
            override val usedFallbackFolder = false
            override val descriptor: ParcelFileDescriptor get() = error("Not used for photos")

            override suspend fun write(bytes: ByteArray) {
                writeError?.let { throw it }
                content = bytes
            }

            override suspend fun publish(): String {
                published[name] = content
                return "content://$name"
            }

            override suspend fun discard() {
                discarded++
            }
        }

        override suspend fun cleanUpOrphans(now: Instant) = Unit
    }

    private class FakeEncoder(private val encode: suspend (PhotoJob) -> ByteArray) : ImageEncoder {
        val jobs = mutableListOf<PhotoJob>()

        var leftTilted = false

        override suspend fun encode(job: PhotoJob): EncodedPhoto {
            jobs += job
            return EncodedPhoto(encode.invoke(job), leftTilted)
        }

        override suspend fun decode(source: PhotoSource, rotation: Int, mirrored: Boolean) = error("Not used")
    }

    private val storage = FakeStorage()
    private val picture = byteArrayOf(1, 2, 3)

    private val noDng = object : DngWriter {
        override suspend fun write(raw: RawSource, rotation: Int, privacy: PrivacyLevel, metadata: PhotoMetadata?) =
            throw IOException("Not used")
    }

    private fun TestScope.saver(encoder: ImageEncoder) = QueuedPhotoSaver(
        backgroundScope,
        encoder,
        storage,
        FileNamer(Clock.fixed(Instant.EPOCH, ZoneOffset.UTC)) { "random" },
        noDng,
    )

    private fun job(
        privacy: PrivacyLevel = PrivacyLevel.PRIVATE,
        format: StillFormat = StillFormat.JPEG,
        source: PhotoSource = PhotoSource.Jpeg(picture),
    ) = PhotoJob(
        source = source,
        rotation = 0,
        mirrored = false,
        metadata = PhotoMetadata(iso = 100, null, null, null, Instant.EPOCH, location = null),
        format = format,
        quality = 95,
        privacy = privacy,
        folderUri = null,
    )

    @Test
    fun `saves the encoded picture under its name and extension`() = runTest {
        val encoder = FakeEncoder { picture }
        assertTrue(saver(encoder).save(job(format = StillFormat.HEIC)) is SaveResult.Saved)
        saver(encoder).save(job(PrivacyLevel.STANDARD, StillFormat.PNG))

        assertEquals(setOf("random.heic", "IMG_19700101_000000_000.png"), storage.published.keys)
        assertArrayEquals(picture, storage.published["random.heic"])
    }

    @Test
    fun `a given name is used for the file`() = runTest {
        saver(FakeEncoder { picture }).save(job().copy(name = "series_1"))
        assertEquals(setOf("series_1.jpg"), storage.published.keys)
    }

    @Test
    fun `a photo that could not be straightened is saved and reported`() = runTest {
        val encoder = FakeEncoder { picture }.apply { leftTilted = true }
        assertTrue((saver(encoder).save(job()) as SaveResult.Saved).leftTilted)
    }

    @Test
    fun `private jobs reach the encoder without metadata`() = runTest {
        val encoder = FakeEncoder { picture }
        saver(encoder).save(job(PrivacyLevel.PRIVATE))
        saver(encoder).save(job(PrivacyLevel.STANDARD))

        assertNull(encoder.jobs[0].metadata)
        assertEquals(100, encoder.jobs[1].metadata?.iso)
    }

    @Test
    fun `three unfinished photos make the saver busy`() = runTest {
        val gate = CompletableDeferred<Unit>()
        val saver = saver(FakeEncoder { gate.await(); picture })

        repeat(2) { launch { saver.save(job()) } }
        runCurrent()
        assertFalse(saver.busy.value)

        launch { saver.save(job()) }
        runCurrent()
        assertTrue(saver.busy.value)

        gate.complete(Unit)
        runCurrent()
        assertFalse(saver.busy.value)
    }

    @Test
    fun `failed stripping saves nothing until the user agrees`() = runTest {
        val encoder = FakeEncoder { if (it.privacy == PrivacyLevel.PRIVATE) throw SanitizeException("odd") else picture }

        val result = saver(encoder).save(job()) as SaveResult.StripFailed
        assertTrue(storage.published.isEmpty())

        assertTrue(result.retryAsIs() is SaveResult.Saved)
        assertArrayEquals(picture, storage.published["random.jpg"])
        assertNull(encoder.jobs.last().metadata)
    }

    @Test
    fun `write error removes the unfinished file`() = runTest {
        storage.writeError = IOException("disk")

        assertEquals(SaveResult.Failed(outOfSpace = false), saver(FakeEncoder { picture }).save(job()))
        assertEquals(1, storage.discarded)
        assertTrue(storage.published.isEmpty())
    }

    @Test
    fun `leaving the screen does not cancel a save`() = runTest {
        val gate = CompletableDeferred<Unit>()
        val saver = saver(FakeEncoder { gate.await(); picture })
        val screen = async { saver.save(job()) }
        runCurrent()

        screen.cancel()
        gate.complete(Unit)
        runCurrent()

        assertEquals(1, storage.published.size)
    }

    @Test
    fun `source is closed after success and failure`() = runTest {
        var closed = 0
        val plane = YuvPlane(ByteBuffer.allocate(0), 0, 1)
        val good = PhotoSource.Yuv(0, 0, plane, plane, plane) { closed++ }
        val bad = PhotoSource.Yuv(0, 0, plane, plane, plane) { closed++ }
        saver(FakeEncoder { picture }).save(job(source = good))
        saver(FakeEncoder { throw IOException("broken") }).save(job(source = bad))

        assertEquals(2, closed)
    }
}
