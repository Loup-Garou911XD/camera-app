// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.core.media

import android.os.ParcelFileDescriptor
import io.github.loupgarou911xd.camera.core.settings.PrivacyLevel
import java.io.IOException
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class VideoSaverTest {
    private val events = mutableListOf<String>()
    private var freeBytes = Long.MAX_VALUE
    private var sanitize: suspend () -> Unit = {}
    private var isSeekable = true
    private var createError: RuntimeException? = null
    private var providerError: RuntimeException? = null

    private inner class FakeStorage : MediaStorage {
        override suspend fun create(name: String, mime: String, folderUri: String?): PendingMedia {
            createError?.let { throw it }
            events += "create $name $mime $folderUri"
            return object : PendingMedia {
                override val usedFallbackFolder = false
                override val descriptor: ParcelFileDescriptor get() = error("Not opened here")

                override suspend fun write(bytes: ByteArray) = error("Not used for video")

                override suspend fun publish(): String {
                    providerError?.let { throw it }
                    events += "publish"
                    return "content://$name"
                }

                override suspend fun discard() {
                    providerError?.let { throw it }
                    events += "discard"
                }
            }
        }

        override suspend fun cleanUpOrphans(now: Instant) = Unit
    }

    private fun TestScope.saver() = PendingVideoSaver(
        scope = backgroundScope,
        storage = FakeStorage(),
        namer = FileNamer(Clock.fixed(Instant.EPOCH, ZoneOffset.UTC)) { "random" },
        freeBytes = { freeBytes },
        isSeekable = { isSeekable },
        sanitize = {
            events += "sanitize"
            sanitize()
        },
    )

    @Test
    fun `private clip is cleaned before it is published`() = runTest {
        val saver = saver()
        val media = saver.begin(PrivacyLevel.PRIVATE, folderUri = null)
        val result = saver.finish(media, PrivacyLevel.PRIVATE, hasContent = true)

        assertEquals(SaveResult.Saved("content://random.mp4", usedFallbackFolder = false), result)
        assertEquals(listOf("create random.mp4 video/mp4 null", "sanitize", "publish"), events)
    }

    @Test
    fun `standard clip is published as recorded`() = runTest {
        val saver = saver()
        val media = saver.begin(PrivacyLevel.STANDARD, folderUri = "content://tree")
        val result = saver.finish(media, PrivacyLevel.STANDARD, hasContent = true)

        assertFalse((result as SaveResult.Saved).usedFallbackFolder)
        assertEquals("publish", events.last())
        assertFalse("sanitize" in events)
    }

    @Test
    fun `folder that cannot hold a recording is replaced by the default one`() = runTest {
        isSeekable = false
        val saver = saver()
        val media = saver.begin(PrivacyLevel.STANDARD, folderUri = "content://tree")
        val created = "create ${FileNamer(Clock.fixed(Instant.EPOCH, ZoneOffset.UTC)) { "random" }
            .name(PrivacyLevel.STANDARD, video = true)}.mp4 video/mp4"
        assertEquals(listOf("$created content://tree", "discard", "$created null"), events)

        val result = saver.finish(media, PrivacyLevel.STANDARD, hasContent = true)
        assertTrue((result as SaveResult.Saved).usedFallbackFolder)
    }

    @Test
    fun `empty clip is discarded`() = runTest {
        val saver = saver()
        val media = saver.begin(PrivacyLevel.PRIVATE, folderUri = null)
        val result = saver.finish(media, PrivacyLevel.PRIVATE, hasContent = false)

        assertEquals(SaveResult.Failed(outOfSpace = false), result)
        assertEquals("discard", events.last())
        assertFalse("publish" in events)
    }

    @Test
    fun `clip that cannot be cleaned is published only if the user agrees`() = runTest {
        sanitize = { throw SanitizeException("Unknown layout") }
        val saver = saver()
        val media = saver.begin(PrivacyLevel.PRIVATE, folderUri = null)
        val result = saver.finish(media, PrivacyLevel.PRIVATE, hasContent = true) as SaveResult.StripFailed
        assertEquals("sanitize", events.last())

        assertEquals(SaveResult.Saved("content://random.mp4", usedFallbackFolder = false), result.retryAsIs())
        assertEquals("publish", events.last())
    }

    @Test
    fun `refused clip is deleted`() = runTest {
        sanitize = { throw SanitizeException("Unknown layout") }
        val saver = saver()
        val media = saver.begin(PrivacyLevel.PRIVATE, folderUri = null)
        val result = saver.finish(media, PrivacyLevel.PRIVATE, hasContent = true) as SaveResult.StripFailed
        result.discard()

        assertEquals("discard", events.last())
        assertFalse("publish" in events)
    }

    @Test
    fun `folder that breaks while recording is a failed save`() = runTest {
        val saver = saver()
        val media = saver.begin(PrivacyLevel.STANDARD, folderUri = null)
        for (error in listOf(SecurityException("Access lost"), IllegalArgumentException("Folder gone"))) {
            providerError = error
            val failed = SaveResult.Failed(outOfSpace = false)
            assertEquals(failed, saver.finish(media, PrivacyLevel.STANDARD, hasContent = true))
            assertEquals(failed, saver.finish(media, PrivacyLevel.STANDARD, hasContent = false))
            sanitize = { throw error }
            assertTrue(saver.finish(media, PrivacyLevel.PRIVATE, hasContent = true) is SaveResult.StripFailed)
        }
    }

    @Test
    fun `folder that refuses a new clip is an input or output error`() = runTest {
        createError = UnsupportedOperationException("Read only")
        val error = runCatching { saver().begin(PrivacyLevel.STANDARD, folderUri = "content://tree") }.exceptionOrNull()
        assertTrue("$error", error is IOException)
    }

    @Test
    fun `clip that cannot be read is kept out of the gallery`() = runTest {
        sanitize = { throw IOException("Read error") }
        val saver = saver()
        val media = saver.begin(PrivacyLevel.PRIVATE, folderUri = null)

        assertTrue(saver.finish(media, PrivacyLevel.PRIVATE, hasContent = true) is SaveResult.StripFailed)
        assertFalse("publish" in events)
    }

    @Test
    fun `leaving the screen does not stop the save`() = runTest {
        val gate = CompletableDeferred<Unit>()
        sanitize = { gate.await() }
        val saver = saver()
        val media = saver.begin(PrivacyLevel.PRIVATE, folderUri = null)
        val screen = launch { saver.finish(media, PrivacyLevel.PRIVATE, hasContent = true) }
        runCurrent()
        screen.cancel()
        gate.complete(Unit)
        runCurrent()

        assertEquals("publish", events.last())
    }

    @Test
    fun `recording needs room for 30 seconds and 100 MB`() = runTest {
        val saver = saver()
        // 8 Mbit/s is 1 MB per second.
        freeBytes = 130_000_000
        assertTrue(saver.hasSpaceFor(8_000_000))
        freeBytes = 129_999_999
        assertFalse(saver.hasSpaceFor(8_000_000))
    }
}
