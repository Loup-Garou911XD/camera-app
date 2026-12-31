// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.feature.capture

import android.graphics.Bitmap
import androidx.annotation.StringRes
import io.github.loupgarou911xd.camera.core.camera.CapturedFrame
import io.github.loupgarou911xd.camera.core.camera.EngineException
import io.github.loupgarou911xd.camera.core.camera.LensCapabilities
import io.github.loupgarou911xd.camera.core.camera.ManualControls
import io.github.loupgarou911xd.camera.core.camera.ManualExposure
import io.github.loupgarou911xd.camera.core.camera.StillRequest
import io.github.loupgarou911xd.camera.core.media.ImageEncoder
import io.github.loupgarou911xd.camera.core.media.PhotoJob
import io.github.loupgarou911xd.camera.core.media.PhotoSource
import io.github.loupgarou911xd.camera.core.media.SaveResult
import io.github.loupgarou911xd.camera.core.media.TrailStack
import io.github.loupgarou911xd.camera.core.settings.AppSettings
import io.github.loupgarou911xd.camera.core.settings.PrivacyLevel
import io.github.loupgarou911xd.camera.core.settings.RawChoice
import io.github.loupgarou911xd.camera.core.settings.StillFormat
import java.io.File
import java.io.IOException
import kotlin.time.Duration.Companion.minutes
import kotlin.time.TimeMark
import kotlin.time.TimeSource
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Where the shots of a series become one picture. Tests replace it, because pictures need a real phone. */
internal interface TrailStore {
    fun begin(): TrailPicture

    /** What an earlier series left behind because it could not finish, or null. */
    fun leftover(): TrailLeftover?
}

internal interface TrailPicture {
    /** The picture so far, small enough for the screen. */
    val view: Bitmap?

    /** Does not close [source]. */
    suspend fun add(source: PhotoSource, rotation: Int, mirrored: Boolean)

    /** Writes a copy that survives a crash. */
    suspend fun keep()

    /** The finished picture, or null if there were no shots. It can still be kept until [discard]. */
    fun take(): PhotoSource?

    fun discard()
}

internal interface TrailLeftover {
    /** Null if it cannot be read. */
    suspend fun take(): PhotoSource?

    fun discard()
}

internal class StackedTrails(private val encoder: ImageEncoder, private val folder: File) : TrailStore {
    override fun begin() = object : TrailPicture {
        private val stack = TrailStack(folder)
        override var view: Bitmap? = null
            private set

        override suspend fun add(source: PhotoSource, rotation: Int, mirrored: Boolean) {
            val shot = encoder.decode(source, rotation, mirrored)
            withContext(Dispatchers.Default) {
                stack.add(shot)
                view = stack.picture?.let(::small)
            }
        }

        override suspend fun keep() = stack.keep()

        /** The saver must not recycle it, because it may have to be kept after all. */
        override fun take() = stack.picture?.let { PhotoSource.Picture(it, onClose = {}) }

        override fun discard() {
            stack.take()?.recycle()
            stack.discard()
        }
    }

    /** Always a new bitmap, because the picture itself changes while the screen shows it. */
    private fun small(picture: Bitmap): Bitmap {
        val scale = VIEW_PX / maxOf(picture.width, picture.height, VIEW_PX).toFloat()
        if (scale == 1f) return picture.copy(Bitmap.Config.ARGB_8888, false)
        val width = (picture.width * scale).toInt().coerceAtLeast(1)
        val height = (picture.height * scale).toInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(picture, width, height, true)
    }

    override fun leftover() = TrailStack.leftover(folder)?.let { file ->
        object : TrailLeftover {
            override suspend fun take() = file.picture()?.let(PhotoSource::Picture)

            override fun discard() = file.discard()
        }
    }

    private companion object {
        const val VIEW_PX = 1_024
    }
}

data class TrailProgress(
    val shots: Int,
    val seconds: Int,
    /** Null if only the user ends the series. */
    val totalSeconds: Int?,
    val picture: Bitmap? = null,
)

/** What the user should know before a long series starts. */
enum class TrailWarning { HEAT, BATTERY, SPACE }

private enum class TrailEnd(
    @StringRes val message: Int,
    /** Said if there was no shot yet. */
    @StringRes val nothing: Int = R.string.trails_nothing,
) {
    TIME(R.string.trails_saved),
    STOPPED(R.string.trails_saved),
    LEFT(R.string.trails_left),
    CAMERA(R.string.trails_lost_camera, R.string.trails_nothing_camera),
    SPACE(R.string.trails_space),
    BATTERY(R.string.trails_battery),
    HEAT(R.string.trails_hot, R.string.trails_nothing_hot),
    FAILED(R.string.trails_failed),
}

/** Runs one series of star trails. Each instance is used once. */
internal class StarTrails(
    private val context: ShotContext,
    private val settings: AppSettings,
    private val picture: TrailPicture,
    private val time: TimeSource,
    private val onProgress: (TrailProgress) -> Unit,
    private val onEnding: () -> Unit,
) {
    private val ending = CompletableDeferred<TrailEnd>()
    private val total = settings.trailMinutes.takeIf { it > 0 }?.minutes
    private val names = SeriesNames()
    private val adding = Mutex()

    /** Describes the finished photo, except for the picture itself. */
    private var description: PhotoJob? = null
    private var progress = TrailProgress(shots = 0, seconds = 0, totalSeconds = total?.inWholeSeconds?.toInt())
        set(value) {
            field = value
            onProgress(value)
        }

    /** Gives up the exposure in progress. Shots that have arrived are kept. */
    fun stop() {
        ending.complete(TrailEnd.STOPPED)
    }

    /** Returns once the photo is saved and the camera has stopped. */
    suspend fun run(request: StillRequest) = coroutineScope {
        val started = time.markNow()
        val work = launch {
            launch { showTime(started) }
            launch {
                context.host.heat.first { it == Heat.CRITICAL }
                ending.complete(TrailEnd.HEAT)
            }
            takeShots(request, started)
        }
        val end = ending.await()
        onEnding()
        work.cancel()
        // A shot that has arrived belongs in the picture. The camera itself may need long to stop, which
        // must not delay the photo, because the app has little time once the user leaves it.
        adding.withLock { finish(end) }
    }

    private suspend fun showTime(started: TimeMark) {
        while (true) {
            val elapsed = started.elapsedNow()
            progress = progress.copy(seconds = elapsed.inWholeSeconds.toInt())
            delay(1_000 - elapsed.inWholeMilliseconds % 1_000)
        }
    }

    private suspend fun takeShots(request: StillRequest, started: TimeMark) {
        try {
            context.engine.captureContinuously(request).collect { frame ->
                withContext(NonCancellable) { adding.withLock { frame.use { add(it) } } }
                val end = reasonToEnd(started) ?: return@collect
                ending.complete(end)
                awaitCancellation()
            }
        } catch (_: EngineException) {
            ending.complete(TrailEnd.CAMERA)
        } catch (_: IOException) {
            ending.complete(TrailEnd.FAILED)
        } catch (_: OutOfMemoryError) {
            ending.complete(TrailEnd.FAILED)
        }
    }

    private suspend fun add(frame: CapturedFrame) {
        val job = context.jobFor(frame).asAgreed()
        // The camera can lose the photo of a RAW and photo pair.
        val source = job.source ?: return
        picture.add(source, job.rotation, job.mirrored)
        if (description == null) description = job.copy(source = null, raw = null, rotation = 0, mirrored = false)
        progress = progress.copy(shots = progress.shots + 1, picture = picture.view)
        if (settings.keepTrailShots) context.save(job.copy(name = names.name(settings.privacy, progress.shots)))
        if (progress.shots % SHOTS_PER_COPY == 0) keep()
    }

    private suspend fun keep() = try {
        picture.keep()
    } catch (_: IOException) {
        // The series is worth more than its copy, and the next one may work.
    }

    /** Settings that change during a long series apply only to later photos. */
    private fun PhotoJob.asAgreed(): PhotoJob {
        val placed = settings.privacy == PrivacyLevel.STANDARD && settings.saveLocation
        return copy(
            format = settings.format,
            quality = settings.quality,
            privacy = settings.privacy,
            folderUri = settings.folderUri,
            metadata = if (placed) metadata else metadata?.copy(location = null),
        )
    }

    private fun reasonToEnd(started: TimeMark): TrailEnd? {
        val battery = context.host.batteryPercent
        return when {
            total != null && started.elapsedNow() >= total -> TrailEnd.TIME
            context.camera.lens?.let { context.host.freeBytes < spaceToFinish(it) } == true -> TrailEnd.SPACE
            battery != null && battery < EMPTY_PERCENT && !context.host.isCharging -> TrailEnd.BATTERY
            else -> null
        }
    }

    private suspend fun finish(end: TrailEnd) {
        val source = picture.take()
        val job = description
        if (source == null || job == null) {
            picture.discard()
            return context.report(CaptureMessage.Note(end.nothing))
        }
        val result = context.save(job.copy(source = source, name = names.base(settings.privacy)))
        // With a copy of everything, the picture is offered again at the next start.
        if (result !is SaveResult.Saved) return keep()
        picture.discard()
        val wasLeft = !context.camera.isOpen && (end == TrailEnd.STOPPED || end == TrailEnd.CAMERA)
        val message = if (wasLeft) TrailEnd.LEFT.message else end.message
        context.report(CaptureMessage.Note(message, listOf(progress.shots)))
    }

    private companion object {
        const val SHOTS_PER_COPY = 10
        const val EMPTY_PERCENT = 5
    }
}

/** The length of a shot is the shutter time on the dial, which starts long, and focus starts far away. */
internal fun trailStart(manual: ManualControls, lens: LensCapabilities) = manual.copy(
    exposure = ManualExposure(
        iso = (manual.exposure?.iso ?: TRAIL_ISO).coerceIn(lens.isoMin, lens.isoMax),
        shutterNs = minOf(LONG_SHOT_NS, lens.shutterMaxNs),
    ),
    focusDioptres = 0f,
)

/** What the separate shots of a series need. Without a time limit, [shots] and [bytes] are for one hour. */
internal data class TrailNeeds(val shots: Int, val bytes: Long)

internal fun trailNeeds(settings: AppSettings, lens: LensCapabilities, shutterNs: Long): TrailNeeds {
    val duration = (settings.trailMinutes.takeIf { it > 0 } ?: 60).minutes.inWholeNanoseconds
    val shots = ((duration + shutterNs - 1) / shutterNs).toInt()
    if (!settings.keepTrailShots) return TrailNeeds(shots, bytes = 0)
    val photo = when (settings.format) {
        StillFormat.PNG -> lens.pixels * 3
        // Rather too much than too little: noise at night does not compress well.
        StillFormat.JPEG, StillFormat.HEIC, StillFormat.WEBP -> lens.pixels / 2
    }
    val raw = lens.rawSize?.takeIf { settings.raw != RawChoice.OFF }?.let { 2L * it.width * it.height } ?: 0
    return TrailNeeds(shots, shots * (photo + raw))
}

internal fun trailWarnings(
    settings: AppSettings,
    lens: LensCapabilities,
    shutterNs: Long,
    host: SeriesHost,
): List<TrailWarning> = buildList {
    if (host.heatNow != Heat.FINE) add(TrailWarning.HEAT)
    val battery = host.batteryPercent
    if (battery != null && battery < LOW_PERCENT && !host.isCharging) add(TrailWarning.BATTERY)
    if (host.freeBytes - spaceToFinish(lens) < trailNeeds(settings, lens, shutterNs).bytes) add(TrailWarning.SPACE)
}

/** Room for the finished photo and its copy, neither of which can be larger than the plain pixels. */
private fun spaceToFinish(lens: LensCapabilities) = lens.pixels * 8 + 100_000_000

private val LensCapabilities.pixels
    get() = (jpegSizes + slowJpegSizes + yuvSizes + slowYuvSizes).maxOfOrNull { it.width.toLong() * it.height } ?: 0

internal const val SHORTEST_TRAIL_LIMIT_NS = 4_000_000_000L
private const val LONG_SHOT_NS = 30_000_000_000L

/** Shows many stars without making the sky too bright, on most phones. */
private const val TRAIL_ISO = 400
private const val LOW_PERCENT = 30
