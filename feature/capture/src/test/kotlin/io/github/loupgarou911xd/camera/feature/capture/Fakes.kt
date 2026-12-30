// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.feature.capture

import android.location.Location
import android.os.ParcelFileDescriptor
import io.github.loupgarou911xd.camera.core.media.PendingMedia
import io.github.loupgarou911xd.camera.core.media.PhotoJob
import io.github.loupgarou911xd.camera.core.media.PhotoSaver
import io.github.loupgarou911xd.camera.core.media.SaveResult
import io.github.loupgarou911xd.camera.core.media.VideoSaver
import io.github.loupgarou911xd.camera.core.settings.AppSettings
import io.github.loupgarou911xd.camera.core.settings.PrivacyLevel
import io.github.loupgarou911xd.camera.core.settings.SettingsRepository
import java.io.IOException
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

    override suspend fun save(job: PhotoJob): SaveResult {
        jobs += job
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
