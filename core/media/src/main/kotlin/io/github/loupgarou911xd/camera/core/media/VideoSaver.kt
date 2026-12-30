// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.core.media

import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import io.github.loupgarou911xd.camera.core.settings.PrivacyLevel
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.withContext

interface VideoSaver {
    /** Creates the file to record into. Pass it to [finish] when recording ends. */
    @Throws(IOException::class)
    suspend fun begin(privacy: PrivacyLevel, folderUri: String?): PendingMedia

    /** Cancelling the caller does not cancel the save. Without [hasContent] the file is deleted. */
    suspend fun finish(media: PendingMedia, privacy: PrivacyLevel, hasContent: Boolean): SaveResult

    /** True if there is room for a useful clip at [bitRate], in bits per second. */
    fun hasSpaceFor(bitRate: Int): Boolean
}

/** Finishes clips in [scope], which should live as long as the app. */
class PendingVideoSaver(
    private val scope: CoroutineScope,
    private val storage: MediaStorage,
    private val namer: FileNamer,
    private val freeBytes: () -> Long,
    private val isSeekable: suspend (PendingMedia) -> Boolean = ::canSeek,
    private val sanitize: suspend (PendingMedia) -> Unit = ::sanitizeInPlace,
) : VideoSaver {
    override suspend fun begin(privacy: PrivacyLevel, folderUri: String?): PendingMedia {
        val name = "${namer.name(privacy, video = true)}.mp4"
        val media = create(name, folderUri)
        if (folderUri == null || media.usedFallbackFolder || isSeekable(media)) return media
        // The recorder has to go back and fill in the header, which some cloud folders do not allow.
        media.discard()
        return CheckedMedia(create(name, folderUri = null), usedFallbackFolder = true)
    }

    private suspend fun create(name: String, folderUri: String?): PendingMedia {
        val media = checked { storage.create(name, MIME, folderUri) }
        return CheckedMedia(media, media.usedFallbackFolder)
    }

    /** Folders belong to other apps, which report problems with all kinds of unchecked exceptions. */
    private class CheckedMedia(
        private val media: PendingMedia,
        override val usedFallbackFolder: Boolean,
    ) : PendingMedia by media {
        override val descriptor get() = checked { media.descriptor }

        override suspend fun publish() = checked { media.publish() }

        override suspend fun discard() = try {
            checked { media.discard() }
        } catch (_: IOException) {
            // The file is out of reach, so there is nothing more to do.
        }
    }

    override suspend fun finish(media: PendingMedia, privacy: PrivacyLevel, hasContent: Boolean): SaveResult =
        scope.async {
            when {
                !hasContent -> {
                    media.discard()
                    SaveResult.Failed(outOfSpace = false)
                }

                privacy == PrivacyLevel.PRIVATE && !isCleaned(media) -> 
                    SaveResult.StripFailed(discard = media::discard) { publish(media) }

                else -> publish(media)
            }
        }.await()

    /** A clip cannot be recorded again, so any problem here leaves the decision to the user. */
    private suspend fun isCleaned(media: PendingMedia): Boolean = try {
        checked { sanitize(media) }
        true
    } catch (_: IOException) {
        false
    }

    private suspend fun publish(media: PendingMedia): SaveResult = try {
        SaveResult.Saved(media.publish(), media.usedFallbackFolder)
    } catch (_: IOException) {
        SaveResult.Failed(outOfSpace = false)
    }

    override fun hasSpaceFor(bitRate: Int): Boolean = freeBytes() >= bitRate / 8L * MIN_SECONDS + RESERVE_BYTES

    private companion object {
        const val MIME = "video/mp4"
        const val MIN_SECONDS = 30
        const val RESERVE_BYTES = 100_000_000L
    }
}

private inline fun <T> checked(action: () -> T): T = try {
    action()
} catch (e: CancellationException) {
    throw e
} catch (e: RuntimeException) {
    throw IOException(e)
}

private suspend fun canSeek(media: PendingMedia): Boolean = withContext(Dispatchers.IO) {
    try {
        media.descriptor.use { Os.lseek(it.fileDescriptor, 0, OsConstants.SEEK_CUR) }
        true
    } catch (_: ErrnoException) {
        false
    } catch (_: IOException) {
        false
    }
}

private suspend fun sanitizeInPlace(media: PendingMedia) = withContext(Dispatchers.IO) {
    media.descriptor.use { file ->
        val input = FileInputStream(file.fileDescriptor).channel
        val output = FileOutputStream(file.fileDescriptor).channel
        Mp4Sanitizer.sanitize(input, output)
        output.force(true)
    }
}
