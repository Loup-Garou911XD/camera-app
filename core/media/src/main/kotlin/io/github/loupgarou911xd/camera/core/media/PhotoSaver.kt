// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.core.media

import android.system.ErrnoException
import android.system.OsConstants
import io.github.loupgarou911xd.camera.core.settings.PrivacyLevel
import io.github.loupgarou911xd.camera.core.settings.StillFormat
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

sealed interface SaveResult {
    enum class Part { PHOTO, RAW }

    /** [missing] is the half of a RAW and photo pair that could not be saved. */
    data class Saved(
        val uri: String,
        val usedFallbackFolder: Boolean,
        val missing: Part? = null,
        /** The photo should have been straightened, but there was not enough memory. */
        val leftTilted: Boolean = false,
    ) : SaveResult

    /**
     * Nothing was saved. [retryAsIs] saves the camera's file with whatever the camera put in it, and
     * [discard] deletes it. Call one of them.
     */
    class StripFailed(val discard: suspend () -> Unit = {}, val retryAsIs: suspend () -> SaveResult) : SaveResult

    data class Failed(val outOfSpace: Boolean) : SaveResult
}

interface PhotoSaver {
    /** True while so many photos are waiting that taking another could run out of memory. */
    val busy: StateFlow<Boolean>

    /** Closes the job's source when done. Cancelling the caller does not cancel the save. */
    suspend fun save(job: PhotoJob): SaveResult
}

/** Saves one photo at a time in [scope], which should live as long as the app. */
class QueuedPhotoSaver(
    private val scope: CoroutineScope,
    private val encoder: ImageEncoder,
    private val storage: MediaStorage,
    private val namer: FileNamer,
    private val dng: DngWriter,
) : PhotoSaver {
    private val oneAtATime = Mutex()
    private val unfinished = MutableStateFlow(0)
    private val _busy = MutableStateFlow(false)
    override val busy = _busy.asStateFlow()

    override suspend fun save(job: PhotoJob): SaveResult {
        val allowed = if (job.privacy == PrivacyLevel.PRIVATE) job.copy(metadata = null) else job
        return enqueue(allowed, namePrivacy = job.privacy)
    }

    private suspend fun enqueue(job: PhotoJob, namePrivacy: PrivacyLevel): SaveResult {
        count(+1)
        return scope.async {
            try {
                oneAtATime.withLock { job.raw.use { job.source.use { saveNow(job, namePrivacy) } } }
            } finally {
                count(-1)
            }
        }.await()
    }

    @Synchronized
    private fun count(change: Int) {
        unfinished.value += change
        _busy.value = unfinished.value >= MAX_UNFINISHED
    }

    private suspend fun saveNow(job: PhotoJob, namePrivacy: PrivacyLevel): SaveResult = try {
        write(job, namePrivacy, encoder.encode(job))
    } catch (_: SanitizeException) {
        SaveResult.StripFailed {
            // The file name stays private even though the contents cannot be cleaned.
            enqueue(job.copy(privacy = PrivacyLevel.STANDARD), namePrivacy)
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: IOException) {
        failure(e)
    } catch (e: RuntimeException) {
        // Codecs and content providers report problems with unchecked exceptions.
        failure(e)
    } catch (e: OutOfMemoryError) {
        failure(e)
    }

    private suspend fun write(job: PhotoJob, namePrivacy: PrivacyLevel, photo: EncodedPhoto): SaveResult {
        val name = "${job.name ?: namer.name(namePrivacy, video = false)}.${job.format.extension}"
        val media = storage.create(name, job.format.mime, job.folderUri)
        var published = false
        try {
            media.write(photo.bytes)
            val uri = media.publish()
            published = true
            return SaveResult.Saved(uri, media.usedFallbackFolder, leftTilted = photo.leftTilted)
        } finally {
            if (!published) withContext(NonCancellable) { media.discard() }
        }
    }

    private fun failure(error: Throwable): SaveResult.Failed {
        val causes = generateSequence(error) { it.cause }
        return SaveResult.Failed(
            outOfSpace = causes.any { it is ErrnoException && it.errno == OsConstants.ENOSPC },
        )
    }

    private companion object {
        const val MAX_UNFINISHED = 3
    }
}

private val StillFormat.extension: String
    get() = when (this) {
        StillFormat.JPEG -> "jpg"
        StillFormat.HEIC -> "heic"
        StillFormat.WEBP -> "webp"
        StillFormat.PNG -> "png"
    }

private val StillFormat.mime: String
    get() = when (this) {
        StillFormat.JPEG -> "image/jpeg"
        StillFormat.HEIC -> "image/heic"
        StillFormat.WEBP -> "image/webp"
        StillFormat.PNG -> "image/png"
    }
