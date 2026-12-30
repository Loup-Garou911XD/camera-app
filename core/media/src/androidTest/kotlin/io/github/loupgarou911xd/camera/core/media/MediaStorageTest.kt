// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.core.media

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.MediaStore
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
import java.time.Duration
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MediaStorageTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val resolver = context.contentResolver
    private val unfinished = File(context.cacheDir, "unfinished")
    private val storage = AndroidMediaStorage(resolver, unfinished)
    private val chosenFolder = File(context.cacheDir, "chosen")
    private val chosenUri = DocumentsContract.buildTreeDocumentUri("${context.packageName}.folder", "root").toString()
    private val name = "test-${UUID.randomUUID()}.jpg"
    private val content = byteArrayOf(1, 2, 3)
    private val saved = mutableListOf<Uri>()

    @After
    fun deleteOwnFiles() {
        saved.forEach { resolver.delete(it, null, null) }
        chosenFolder.deleteRecursively()
        unfinished.deleteRecursively()
    }

    private fun findFolder(): String? = resolver.query(
        MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
        arrayOf(MediaStore.MediaColumns.RELATIVE_PATH),
        "${MediaStore.MediaColumns.DISPLAY_NAME} = ?",
        arrayOf(name),
        null,
    )!!.use { if (it.moveToFirst()) it.getString(0) else null }

    private fun create(folderUri: String? = null) = runBlocking { storage.create(name, "image/jpeg", folderUri) }

    @Test
    fun fileAppearsOnlyOncePublished(): Unit = runBlocking {
        val pending = create()
        pending.write(content)
        assertEquals(null, findFolder())

        val uri = Uri.parse(pending.publish()).also { saved += it }
        assertEquals("DCIM/Camera/", findFolder())
        assertArrayEquals(content, resolver.openInputStream(uri)!!.use { it.readBytes() })
    }

    @Test
    fun discardedFileIsGone(): Unit = runBlocking {
        val pending = create()
        pending.write(content)
        pending.discard()
        assertEquals(null, findFolder())
    }

    @Test
    fun cleanUpRemovesOnlyOldLeftovers(): Unit = runBlocking {
        val pending = create()
        pending.write(content)

        storage.cleanUpOrphans(Instant.now())
        saved += Uri.parse(pending.publish())
        assertTrue("fresh file was removed", findFolder() != null)

        val old = storage.create("old-$name", "image/jpeg", null)
        storage.cleanUpOrphans(Instant.now() + Duration.ofHours(2))
        assertTrue("old leftover survived", runCatching { old.write(content); old.publish() }.getOrNull() == null)
        assertTrue("published file was removed", findFolder() != null)
    }

    @Test
    fun cleanUpRemovesUnfinishedFilesFromAChosenFolder(): Unit = runBlocking {
        val finished = storage.create("finished.jpg", "image/jpeg", chosenUri)
        finished.write(content)
        finished.publish()
        storage.create("refused.jpg", "image/jpeg", chosenUri).discard()
        // As if the app had been killed while it was writing.
        storage.create("broken.mp4", "video/mp4", chosenUri).write(content)
        assertEquals(setOf("finished.jpg", "broken.mp4"), chosenFolder.list()!!.toSet())

        val nextStart = AndroidMediaStorage(resolver, unfinished)
        nextStart.cleanUpOrphans(Instant.now())
        assertTrue("fresh file was removed", "broken.mp4" in chosenFolder.list()!!)
        nextStart.cleanUpOrphans(Instant.now() + Duration.ofHours(2))
        assertEquals(listOf("finished.jpg"), chosenFolder.list()!!.toList())
        assertEquals(0, unfinished.list()!!.size)
    }

    @Test
    fun unreachableFolderFallsBackToTheDefault(): Unit = runBlocking {
        assertFalse(create().also { it.discard() }.usedFallbackFolder)

        val lost = "content://com.android.externalstorage.documents/tree/primary%3AGone"
        val pending = create(lost)
        assertTrue(pending.usedFallbackFolder)
        pending.write(content)
        saved += Uri.parse(pending.publish())
        assertEquals("DCIM/Camera/", findFolder())
    }
}
