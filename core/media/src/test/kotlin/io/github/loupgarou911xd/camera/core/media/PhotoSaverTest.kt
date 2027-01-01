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
        val types = mutableListOf<String>()

        /** Which file cannot be written, by the end of its name. */
        var unwritable: String? = null
        var discarded = 0
        var writeError: IOException? = null

        override suspend fun create(name: String, mime: String, folderUri: String?) = object : PendingMedia {
            private var content = ByteArray(0)
            override val usedFallbackFolder = false
            override val descriptor: ParcelFileDescriptor get() = error("Not used for photos")

            override suspend fun write(bytes: ByteArray) {
                writeError?.let { throw it }
                if (unwritable != null && name.endsWith(unwritable!!)) throw IOException("disk")
                content = bytes
            }

            override suspend fun publish(): String {
                published[name] = content
                types += mime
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
        var isReduced = false

        override suspend fun encode(job: PhotoJob): EncodedPhoto {
            jobs += job
            return EncodedPhoto(encode.invoke(job), leftTilted, isReduced)
        }

        override suspend fun decode(source: PhotoSource, rotation: Int, mirrored: Boolean) = error("Not used")
    }

    private val storage = FakeStorage()
    private val picture = byteArrayOf(1, 2, 3)

    private val order = mutableListOf<String>()

    private inner class FakeRaw : RawSource {
        var closed = 0

        override fun close() {
            closed++
            order += "raw closed"
        }
    }

    private inner class FakeDng(private val write: (PrivacyLevel) -> ByteArray = { sensorData }) : DngWriter {
        var metadata: PhotoMetadata? = null

        override suspend fun write(
            raw: RawSource,
            rotation: Int,
            privacy: PrivacyLevel,
            metadata: PhotoMetadata?,
        ): ByteArray {
            check((raw as FakeRaw).closed == 0) { "The picture is gone" }
            order += "raw read"
            this.metadata = metadata
            return write(privacy)
        }
    }

    private val sensorData = byteArrayOf(4, 5, 6)
    private var dng: DngWriter = FakeDng()

    private fun TestScope.saver(encoder: ImageEncoder) = QueuedPhotoSaver(
        backgroundScope,
        encoder,
        storage,
        FileNamer(Clock.fixed(Instant.EPOCH, ZoneOffset.UTC)) { "random" },
        dng,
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

    private val raw = FakeRaw()

    private fun pair(privacy: PrivacyLevel = PrivacyLevel.PRIVATE) = job(privacy).copy(raw = raw)

    @Test
    fun `a pair becomes two files with one name`() = runTest {
        val encoder = FakeEncoder { order += "photo encoded"; picture }
        assertEquals(SaveResult.Saved("content://random.jpg", false), saver(encoder).save(pair()))

        assertEquals(setOf("random.dng", "random.jpg"), storage.published.keys)
        assertArrayEquals(sensorData, storage.published["random.dng"])
        assertArrayEquals(picture, storage.published["random.jpg"])
        assertEquals(listOf("image/x-adobe-dng", "image/jpeg"), storage.types)
        // The camera gets its picture back before the slower half of the work.
        assertEquals(listOf("raw read", "raw closed", "photo encoded"), order)
    }

    @Test
    fun `a pair keeps the name it is given`() = runTest {
        saver(FakeEncoder { picture }).save(pair().copy(name = "series_2"))
        assertEquals(setOf("series_2.dng", "series_2.jpg"), storage.published.keys)
    }

    @Test
    fun `RAW alone is one file`() = runTest {
        val result = saver(FakeEncoder { error("There is no photo") }).save(pair().copy(source = null))
        assertEquals(SaveResult.Saved("content://random.dng", false), result)
        assertEquals(setOf("random.dng"), storage.published.keys)
    }

    @Test
    fun `RAW gets metadata only if the photo would`() = runTest {
        val writer = FakeDng().also { dng = it }
        saver(FakeEncoder { picture }).save(pair())
        assertNull(writer.metadata)
        saver(FakeEncoder { picture }).save(pair(PrivacyLevel.STANDARD).copy(raw = FakeRaw()))
        assertEquals(100, writer.metadata?.iso)
    }

    @Test
    fun `a photo is kept when RAW fails, and the other way round`() = runTest {
        storage.unwritable = "dng"
        assertEquals(
            SaveResult.Saved("content://random.jpg", false, missing = SaveResult.Part.RAW),
            saver(FakeEncoder { picture }).save(pair()),
        )
        storage.unwritable = "jpg"
        assertEquals(
            SaveResult.Saved("content://random.dng", false, missing = SaveResult.Part.PHOTO),
            saver(FakeEncoder { picture }).save(pair().copy(raw = FakeRaw())),
        )
        assertEquals(2, storage.discarded)
    }

    @Test
    fun `too little memory for RAW keeps the photo`() = runTest {
        dng = FakeDng { throw OutOfMemoryError() }
        val result = saver(FakeEncoder { picture }).save(pair()) as SaveResult.Saved
        assertEquals(SaveResult.Part.RAW, result.missing)
    }

    @Test
    fun `a pair fails only if both halves do`() = runTest {
        storage.writeError = IOException("disk")
        assertEquals(SaveResult.Failed(outOfSpace = false), saver(FakeEncoder { picture }).save(pair()))
    }

    @Test
    fun `a pair counts once`() = runTest {
        val gate = CompletableDeferred<Unit>()
        val saver = saver(FakeEncoder { gate.await(); picture })
        repeat(2) { launch { saver.save(pair().copy(raw = FakeRaw())) } }
        runCurrent()
        assertFalse(saver.busy.value)
        launch { saver.save(pair()) }
        runCurrent()
        assertTrue(saver.busy.value)
        gate.complete(Unit)
        runCurrent()
        assertFalse(saver.busy.value)
    }

    @Test
    fun `both sources are closed once on every path`() = runTest {
        val plane = YuvPlane(ByteBuffer.allocate(0), 0, 1)
        val good = FakeDng()
        val writers = listOf(good, FakeDng { throw IOException("broken") }, FakeDng { throw SanitizeException("odd") })
        val encoders = listOf(FakeEncoder { picture }, FakeEncoder { throw IOException("broken") }, FakeEncoder { throw SanitizeException("odd") })
        for (writer in writers) for (encoder in encoders) {
            dng = writer
            var closed = 0
            val sensor = FakeRaw()
            val photo = PhotoSource.Yuv(0, 0, plane, plane, plane) { closed++ }
            saver(encoder).save(pair().copy(source = photo, raw = sensor))
            assertEquals(1 to 1, closed to sensor.closed)
        }
    }

    @Test
    fun `RAW that cannot be cleaned is asked about alone`() = runTest {
        dng = FakeDng { if (it == PrivacyLevel.PRIVATE) throw SanitizeException("odd") else sensorData }
        val result = saver(FakeEncoder { picture }).save(pair()) as SaveResult.StripFailed
        assertEquals(setOf("random.jpg"), storage.published.keys)
        assertEquals("content://random.jpg", result.saved?.uri)

        assertEquals(SaveResult.Saved("content://random.jpg", false), result.retryAsIs())
        assertArrayEquals(sensorData, storage.published["random.dng"])
        assertEquals(2, storage.published.size)
        assertEquals(1, raw.closed)
    }

    @Test
    fun `a photo that cannot be cleaned is asked about alone`() = runTest {
        val encoder = FakeEncoder { if (it.privacy == PrivacyLevel.PRIVATE) throw SanitizeException("odd") else picture }
        val result = saver(encoder).save(pair()) as SaveResult.StripFailed
        assertEquals(setOf("random.dng"), storage.published.keys)

        assertEquals(SaveResult.Saved("content://random.jpg", false), result.retryAsIs())
        assertEquals(setOf("random.dng", "random.jpg"), storage.published.keys)
    }

    @Test
    fun `one question covers both halves`() = runTest {
        dng = FakeDng { if (it == PrivacyLevel.PRIVATE) throw SanitizeException("odd") else sensorData }
        val encoder = FakeEncoder { if (it.privacy == PrivacyLevel.PRIVATE) throw SanitizeException("odd") else picture }
        val result = saver(encoder).save(pair()) as SaveResult.StripFailed
        assertTrue(storage.published.isEmpty())
        assertNull(result.saved)

        assertTrue(result.retryAsIs() is SaveResult.Saved)
        assertEquals(setOf("random.dng", "random.jpg"), storage.published.keys)
    }

    @Test
    fun `a photo that was made smaller is reported`() = runTest {
        for (isReduced in listOf(false, true)) {
            val saver = saver(FakeEncoder { picture }.apply { this.isReduced = isReduced })
            assertEquals(isReduced, (saver.save(job()) as SaveResult.Saved).isReduced)
            dng = FakeDng { throw IOException("broken") }
            val half = saver(FakeEncoder { picture }.apply { this.isReduced = isReduced }).save(pair()) as SaveResult.Saved
            assertEquals(SaveResult.Part.RAW to isReduced, half.missing to half.isReduced)
        }
    }

    @Test
    fun `a merged photo that waits takes the room of two`() = runTest {
        val gate = CompletableDeferred<Unit>()
        val saver = saver(FakeEncoder { gate.await(); picture })
        fun merged() = job().copy(source = PhotoSource.Made(make = { error("Not needed") }, onClose = {}))

        launch { saver.save(merged()) }
        runCurrent()
        assertFalse("The next one can be taken", saver.busy.value)
        launch { saver.save(merged()) }
        runCurrent()
        assertTrue("A third would not fit", saver.busy.value)

        gate.complete(Unit)
        runCurrent()
        assertFalse(saver.busy.value)
    }

    @Test
    fun `a photo that takes all the room keeps the saver busy until it is saved or lost`() = runTest {
        for (error in listOf(null, IOException("disk"), OutOfMemoryError("test"))) {
            val before = CompletableDeferred<Unit>()
            val gate = CompletableDeferred<Unit>()
            val saver = saver(
                FakeEncoder {
                    if (it.source !is PhotoSource.Made) before.await() else gate.await()
                    if (it.source is PhotoSource.Made) error?.let { lost -> throw lost }
                    picture
                },
            )
            var closed = 0
            val large = PhotoSource.Made(make = { error("Not needed") }, takesAllRoom = true, onClose = { closed++ })
            launch { saver.save(job()) }
            runCurrent()
            assertFalse(saver.busy.value)
            val result = async { saver.save(job(source = large)) }
            runCurrent()
            assertTrue("It waits", saver.busy.value)
            before.complete(Unit)
            runCurrent()
            assertTrue("It is being saved", saver.busy.value)
            gate.complete(Unit)
            runCurrent()
            assertFalse("$error", saver.busy.value)
            assertEquals(error == null, result.await() is SaveResult.Saved)
            assertEquals(1, closed)
        }
    }
}
