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
        /** The photo should have been larger, but there was not enough memory. */
        val isReduced: Boolean = false,
    ) : SaveResult

    /**
     * Some of it was not saved. [retryAsIs] saves the camera's file with whatever the camera put in it, and
     * [discard] deletes it. Call one of them. [saved] is the other half of a RAW and photo pair, if that
     * one is safe already.
     */
    class StripFailed(
        val discard: suspend () -> Unit = {},
        val saved: Saved? = null,
        val retryAsIs: suspend () -> SaveResult,
    ) : SaveResult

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
        val name = job.name ?: namer.name(job.privacy, video = false)
        return inTurn(job.source.room) {
            allowed.source.use {
                // RAW comes first because the camera has room for only a few of its pictures.
                val raw = allowed.raw?.use { attempt { saveRaw(it, allowed, name) } }
                val photo = allowed.source?.let { attempt { savePhoto(allowed, name) } }
                joined(photo, raw)
            }
        }
    }

    private val PhotoSource?.room
        get() = when {
            this !is PhotoSource.Made -> 1
            takesAllRoom -> MAX_UNFINISHED
            else -> ROOM_OF_MERGED
        }

    /** Takes the [room] of so many waiting photos, whatever [work] saves. */
    private suspend fun <T> inTurn(room: Int = 1, work: suspend () -> T): T {
        count(+room)
        return scope.async {
            try {
                oneAtATime.withLock { work() }
            } finally {
                count(-room)
            }
        }.await()
    }

    @Synchronized
    private fun count(change: Int) {
        unfinished.value += change
        _busy.value = unfinished.value >= MAX_UNFINISHED
    }

    private suspend fun attempt(work: suspend () -> SaveResult): SaveResult = try {
        work()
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

    private suspend fun savePhoto(job: PhotoJob, name: String): SaveResult {
        val photo = try {
            encoder.encode(job)
        } catch (_: SanitizeException) {
            return SaveResult.StripFailed {
                // The file name stays private even though the contents cannot be cleaned.
                inTurn { attempt { savePhoto(job.copy(privacy = PrivacyLevel.STANDARD), name) } }
            }
        }
        return write("$name.${job.format.extension}", job.format.mime, job.folderUri, photo.bytes)
            .copy(leftTilted = photo.leftTilted, isReduced = photo.isReduced)
    }

    private suspend fun saveRaw(raw: RawSource, job: PhotoJob, name: String): SaveResult {
        val file = try {
            dng.write(raw, job.rotation, job.privacy, job.metadata)
        } catch (_: SanitizeException) {
            // The camera needs its picture back, so the file is made now in case the user wants it as it is.
            val original = dng.write(raw, job.rotation, PrivacyLevel.STANDARD, job.metadata)
            return SaveResult.StripFailed { inTurn { attempt { write("$name.dng", DNG_MIME, job.folderUri, original) } } }
        }
        return write("$name.dng", DNG_MIME, job.folderUri, file)
    }

    private suspend fun write(name: String, mime: String, folderUri: String?, bytes: ByteArray): SaveResult.Saved {
        val media = storage.create(name, mime, folderUri)
        var published = false
        try {
            media.write(bytes)
            val uri = media.publish()
            published = true
            return SaveResult.Saved(uri, media.usedFallbackFolder)
        } finally {
            if (!published) withContext(NonCancellable) { media.discard() }
        }
    }

    /** One result for both halves of a shot. A half that was not wanted is null. */
    private fun joined(photo: SaveResult?, raw: SaveResult?): SaveResult {
        if (photo == null || raw == null) return photo ?: raw ?: SaveResult.Failed(outOfSpace = false)
        if (photo is SaveResult.StripFailed || raw is SaveResult.StripFailed) {
            return SaveResult.StripFailed(
                discard = { for (half in listOf(photo, raw)) (half as? SaveResult.StripFailed)?.discard?.invoke() },
                saved = photo as? SaveResult.Saved ?: raw as? SaveResult.Saved,
                retryAsIs = { joined(photo.settled(), raw.settled()) },
            )
        }
        return when {
            photo is SaveResult.Saved && raw is SaveResult.Saved ->
                photo.copy(usedFallbackFolder = photo.usedFallbackFolder || raw.usedFallbackFolder)

            photo is SaveResult.Saved -> photo.copy(missing = SaveResult.Part.RAW)
            raw is SaveResult.Saved -> raw.copy(missing = SaveResult.Part.PHOTO)
            else -> SaveResult.Failed(listOf(photo, raw).any { it is SaveResult.Failed && it.outOfSpace })
        }
    }

    private suspend fun SaveResult.settled() = if (this is SaveResult.StripFailed) retryAsIs() else this

    private fun failure(error: Throwable): SaveResult.Failed {
        val causes = generateSequence(error) { it.cause }
        return SaveResult.Failed(
            outOfSpace = causes.any { it is ErrnoException && it.errno == OsConstants.ENOSPC },
        )
    }

    private companion object {
        const val MAX_UNFINISHED = 3

        /** Until it is finished, a merged photo holds far more memory. One may wait while the next is taken. */
        const val ROOM_OF_MERGED = 2
        const val DNG_MIME = "image/x-adobe-dng"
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
