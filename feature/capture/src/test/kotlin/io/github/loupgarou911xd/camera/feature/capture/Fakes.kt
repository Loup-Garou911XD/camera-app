// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.feature.capture

import android.location.Location
import android.os.ParcelFileDescriptor
import io.github.loupgarou911xd.camera.core.camera.CaptureControls
import io.github.loupgarou911xd.camera.core.camera.CaptureMode
import io.github.loupgarou911xd.camera.core.camera.CapturedFrame
import io.github.loupgarou911xd.camera.core.camera.FakeCameraEngine
import io.github.loupgarou911xd.camera.core.camera.ImageData
import io.github.loupgarou911xd.camera.core.camera.LensCapabilities
import io.github.loupgarou911xd.camera.core.camera.ManualControls
import io.github.loupgarou911xd.camera.core.camera.limitedTo
import io.github.loupgarou911xd.camera.core.media.EncodedPhoto
import io.github.loupgarou911xd.camera.core.media.ImageEncoder
import io.github.loupgarou911xd.camera.core.media.MediaStorage
import io.github.loupgarou911xd.camera.core.media.PendingMedia
import io.github.loupgarou911xd.camera.core.media.PhotoJob
import io.github.loupgarou911xd.camera.core.media.PhotoMetadata
import io.github.loupgarou911xd.camera.core.media.PhotoSaver
import io.github.loupgarou911xd.camera.core.media.PhotoSource
import io.github.loupgarou911xd.camera.core.media.SaveResult
import io.github.loupgarou911xd.camera.core.media.VideoSaver
import io.github.loupgarou911xd.camera.core.media.YuvPlane
import io.github.loupgarou911xd.camera.core.settings.AppSettings
import io.github.loupgarou911xd.camera.core.settings.PrivacyLevel
import io.github.loupgarou911xd.camera.core.settings.SettingsRepository
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.time.Instant
import kotlin.time.TimeSource
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

internal class FakeSettings(initial: AppSettings = AppSettings()) : SettingsRepository {
    override val settings = MutableStateFlow(initial)

    override suspend fun update(change: (AppSettings) -> AppSettings) = settings.update(change)
}

internal class FakeSaver : PhotoSaver {
    override val busy = MutableStateFlow(false)
    val jobs = mutableListOf<PhotoJob>()
    var result: SaveResult = SaveResult.Saved("content://1", usedFallbackFolder = false)

    /** When set, saves are not done until this completes. */
    var pending: CompletableDeferred<Unit>? = null

    override suspend fun save(job: PhotoJob): SaveResult {
        jobs += job
        val result = result
        pending?.await()
        return result
    }
}

internal class FakeLocation : LocationSource {
    var requests = 0

    override suspend fun current(): Location? {
        requests++
        return null
    }
}

internal class FakeVideoSaver : VideoSaver {
    /** What happened to each clip, in order. */
    val events = mutableListOf<String>()
    var hasSpace = true
    var canCreate = true
    var result: SaveResult = SaveResult.Saved("content://clip", usedFallbackFolder = false)

    override suspend fun begin(privacy: PrivacyLevel, folderUri: String?): PendingMedia {
        if (!canCreate) throw IOException("No storage")
        events += "begin $privacy $folderUri"
        return object : PendingMedia {
            override val usedFallbackFolder = false
            override val descriptor get() = ParcelFileDescriptor(null as ParcelFileDescriptor?)

            override suspend fun write(bytes: ByteArray) = error("Not used for video")

            override suspend fun publish() = error("The saver does this")

            override suspend fun discard() {
                events += "discard"
            }
        }
    }

    override suspend fun finish(media: PendingMedia, privacy: PrivacyLevel, hasContent: Boolean): SaveResult {
        events += "finish $privacy $hasContent"
        return result
    }

    override fun hasSpaceFor(bitRate: Int) = hasSpace
}

/** Everything can be written and is forgotten at once. */
internal object FakeStorage : MediaStorage {
    override suspend fun create(name: String, mime: String, folderUri: String?) = object : PendingMedia {
        override val usedFallbackFolder = false
        override val descriptor get() = error("Not used for photos")

        override suspend fun write(bytes: ByteArray) = Unit
        override suspend fun publish() = "content://$name"
        override suspend fun discard() = Unit
    }

    override suspend fun cleanUpOrphans(now: Instant) = Unit
}

internal object FakeEncoder : ImageEncoder {
    override suspend fun encode(job: PhotoJob) = EncodedPhoto(ByteArray(0))

    override suspend fun decode(source: PhotoSource, rotation: Int, mirrored: Boolean) = error("Set up your own encoder")
}

internal class FakeSeriesHost(override val folder: File = File("unused")) : SeriesHost {
    override var batteryPercent: Int? = 80
    override var isCharging = false
    override var freeBytes = Long.MAX_VALUE
    override val heat = MutableStateFlow(Heat.FINE)
    override val heatNow get() = heat.value
    override var turning: Flow<Turned>? = null
}

/** The rest of the capture screen, for testing one of its parts alone. */
internal class FakeShotContext(
    override val scope: CoroutineScope,
    override val engine: FakeCameraEngine,
    lens: LensCapabilities = engine.lenses.value.first(),
    mode: CaptureMode = CaptureMode.PRO,
    override val settings: FakeSettings = FakeSettings(),
    override val encoder: ImageEncoder = FakeEncoder,
    override val host: FakeSeriesHost = FakeSeriesHost(),
    time: TimeSource = TimeSource.Monotonic,
) : ShotContext {
    override val liveFrames = LiveFrames(engine, time)
    override val cameras = MutableStateFlow(CameraSetup(mode, lens, isOpen = true))
    override val camera get() = cameras.value
    override val deviceRotation = 0
    override fun tiltForPhoto(): Float? = null

    /** Every photo that was asked for, with its own values and name. */
    val shots = mutableListOf<Pair<ManualControls?, String?>>()
    val saved = mutableListOf<PhotoJob>()
    val messages = mutableListOf<CaptureMessage>()

    /** What the photos say about themselves. */
    var metadata: PhotoMetadata? = null

    /** What happens when a photo is taken. Its result tells whether that worked. */
    var onShoot: suspend () -> Boolean = { true }

    override fun setControls(change: CaptureControls.() -> CaptureControls) {
        cameras.update { setup ->
            val changed = setup.controls.change()
            setup.copy(controls = changed.copy(manual = changed.manual.limitedTo(setup.lens!!)))
        }
        engine.update(camera.controls)
    }

    /** Everything the camera was held at, with null for letting go. */
    val holds = mutableListOf<ManualControls?>()

    override fun hold(manual: ManualControls?) {
        if (manual == holds.lastOrNull()) return
        holds += manual
        engine.update(camera.controls.copy(manual = manual ?: camera.controls.manual))
    }

    override suspend fun shoot(manual: ManualControls?, name: ((PrivacyLevel) -> String)?): Boolean {
        shots += manual to name?.invoke(settings.settings.value.privacy)
        return onShoot()
    }

    override suspend fun jobFor(frame: CapturedFrame, name: String?) = PhotoJob(
        source = when (val photo = frame.photo) {
            null -> null
            is ImageData.Jpeg -> PhotoSource.Jpeg(photo.bytes)
            is ImageData.Yuv -> YuvPlane(ByteBuffer.allocate(0), 0, 1).let { PhotoSource.Yuv(0, 0, it, it, it, onClose = photo::close) }
        },
        rotation = frame.rotationDegrees,
        mirrored = frame.mirrored,
        metadata = metadata,
        format = settings.settings.value.format,
        quality = settings.settings.value.quality,
        privacy = settings.settings.value.privacy,
        folderUri = settings.settings.value.folderUri,
        name = name,
    )

    override suspend fun save(job: PhotoJob): SaveResult {
        saved += job
        return SaveResult.Saved("content://${saved.size}", usedFallbackFolder = false)
    }

    override fun report(message: CaptureMessage) {
        messages += message
    }
}
