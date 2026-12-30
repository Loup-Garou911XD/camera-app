// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.core.media

import android.net.Uri
import android.os.ParcelFileDescriptor
import java.io.File
import java.time.Instant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Keeps files in [folder], inside the app, until somebody decides what happens to them. */
class CacheStorage(private val folder: File) : MediaStorage {
    override suspend fun create(name: String, mime: String, folderUri: String?): PendingMedia =
        withContext(Dispatchers.IO) {
            folder.mkdirs()
            CachedMedia(File(folder, name))
        }

    override suspend fun cleanUpOrphans(now: Instant) {
        withContext(Dispatchers.IO) { folder.deleteRecursively() }
    }

    private class CachedMedia(private val file: File) : PendingMedia {
        override val usedFallbackFolder = false

        override val descriptor: ParcelFileDescriptor
            get() = ParcelFileDescriptor.open(
                file,
                ParcelFileDescriptor.MODE_READ_WRITE or ParcelFileDescriptor.MODE_CREATE,
            )

        override suspend fun write(bytes: ByteArray) = withContext(Dispatchers.IO) { file.writeBytes(bytes) }

        override suspend fun publish(): String = Uri.fromFile(file).toString()

        override suspend fun discard() {
            withContext(Dispatchers.IO) { file.delete() }
        }
    }
}
