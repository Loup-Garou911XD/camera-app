// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.core.media

import android.content.ContentResolver
import android.content.ContentUris
import android.content.ContentValues
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.MediaStore.MediaColumns
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.time.Duration
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** A file that other apps should not see until [publish]. */
interface PendingMedia {
    /** True if the chosen folder could not be used and the default was taken instead. */
    val usedFallbackFolder: Boolean

    /** Opens the file for reading and writing. The caller closes it. */
    val descriptor: ParcelFileDescriptor

    suspend fun write(bytes: ByteArray)

    /** Returns the file's content address. */
    suspend fun publish(): String

    suspend fun discard()
}

interface MediaStorage {
    /** [name] includes the extension. A null [folderUri] means the default camera folder. */
    suspend fun create(name: String, mime: String, folderUri: String?): PendingMedia

    /** Deletes files this app started but never finished, for example because it was killed. */
    suspend fun cleanUpOrphans(now: Instant = Instant.now())
}

/** [unfinished] is a folder inside the app that remembers which files elsewhere are not finished. */
class AndroidMediaStorage(private val resolver: ContentResolver, private val unfinished: File) : MediaStorage {
    override suspend fun create(name: String, mime: String, folderUri: String?): PendingMedia =
        withContext(Dispatchers.IO) {
            folderUri?.let { createInFolder(name, mime, Uri.parse(it)) }
                ?: createInGallery(name, mime, usedFallback = folderUri != null)
        }

    private fun createInFolder(name: String, mime: String, tree: Uri): PendingMedia? = try {
        val folder = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        DocumentsContract.createDocument(resolver, folder, mime, name)?.let { FolderMedia(it, remember(it)) }
    } catch (_: FileNotFoundException) {
        null
    } catch (_: SecurityException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    }

    private fun createInGallery(name: String, mime: String, usedFallback: Boolean): PendingMedia {
        val collection = if (mime.startsWith("video/")) VIDEOS else IMAGES
        val values = ContentValues().apply {
            put(MediaColumns.DISPLAY_NAME, name)
            put(MediaColumns.MIME_TYPE, mime)
            put(MediaColumns.RELATIVE_PATH, DEFAULT_FOLDER)
            put(MediaColumns.IS_PENDING, 1)
        }
        val uri = try {
            resolver.insert(collection, values)
        } catch (e: IllegalStateException) {
            throw IOException("Storage is not available", e)
        } ?: throw IOException("Could not create the file")
        return GalleryMedia(uri, usedFallback)
    }

    override suspend fun cleanUpOrphans(now: Instant) = withContext(Dispatchers.IO) {
        val before = (now - ORPHAN_AGE).epochSecond
        for (collection in listOf(IMAGES, VIDEOS)) {
            pendingItems(collection, before).forEach { resolver.delete(it, null, null) }
        }
        for (note in unfinished.listFiles().orEmpty().filter { it.lastModified() / 1000 < before }) {
            try {
                deleteDocument(Uri.parse(note.readText()))
            } catch (_: RuntimeException) {
                // The folder is gone or no longer allowed, so the file is out of reach.
            }
            note.delete()
        }
    }

    /** Leaves a note about a file that is not finished, for [cleanUpOrphans]. */
    private fun remember(uri: Uri): File {
        unfinished.mkdirs()
        return File(unfinished, UUID.randomUUID().toString()).apply { writeText(uri.toString()) }
    }

    private fun deleteDocument(uri: Uri) {
        try {
            DocumentsContract.deleteDocument(resolver, uri)
        } catch (_: FileNotFoundException) {
            // Already gone.
        }
    }

    /** Without storage permission, Android only ever lists this app's own pending files. */
    private fun pendingItems(collection: Uri, before: Long): List<Uri> {
        val selection = "${MediaColumns.IS_PENDING} = 1 AND ${MediaColumns.DATE_ADDED} < ?"
        val arguments = arrayOf(before.toString())
        val columns = arrayOf(MediaColumns._ID)
        val cursor = if (Build.VERSION.SDK_INT >= 30) {
            val query = Bundle().apply {
                putString(ContentResolver.QUERY_ARG_SQL_SELECTION, selection)
                putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, arguments)
                putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_INCLUDE)
            }
            resolver.query(collection, columns, query, null)
        } else {
            @Suppress("DEPRECATION")
            resolver.query(MediaStore.setIncludePending(collection), columns, selection, arguments, null)
        }
        return cursor?.use {
            buildList { while (it.moveToNext()) add(ContentUris.withAppendedId(collection, it.getLong(0))) }
        }.orEmpty()
    }

    private abstract inner class ContentMedia(protected val uri: Uri) : PendingMedia {
        override val descriptor: ParcelFileDescriptor
            get() = resolver.openFileDescriptor(uri, "rw") ?: throw IOException("Could not open the file")

        override suspend fun write(bytes: ByteArray) = withContext(Dispatchers.IO) {
            val output = resolver.openOutputStream(uri, "w") ?: throw IOException("Could not open the file")
            output.use { it.write(bytes) }
        }
    }

    private inner class GalleryMedia(uri: Uri, override val usedFallbackFolder: Boolean) : ContentMedia(uri) {
        override suspend fun publish(): String = withContext(Dispatchers.IO) {
            val visible = ContentValues().apply { put(MediaColumns.IS_PENDING, 0) }
            if (resolver.update(uri, visible, null, null) == 0) throw IOException("The file is gone")
            uri.toString()
        }

        override suspend fun discard() = withContext(Dispatchers.IO) {
            resolver.delete(uri, null, null)
            Unit
        }
    }

    /** Folders picked by the user have no pending state, so unfinished files are visible there. [note] marks them. */
    private inner class FolderMedia(uri: Uri, private val note: File) : ContentMedia(uri) {
        override val usedFallbackFolder = false

        override suspend fun publish(): String = withContext(Dispatchers.IO) {
            note.delete()
            uri.toString()
        }

        override suspend fun discard() = withContext(Dispatchers.IO) {
            deleteDocument(uri)
            note.delete()
            Unit
        }
    }

    private companion object {
        const val DEFAULT_FOLDER = "DCIM/Camera"
        val ORPHAN_AGE: Duration = Duration.ofHours(1)
        val IMAGES: Uri = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val VIDEOS: Uri = MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
    }
}
