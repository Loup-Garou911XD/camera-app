// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.feature.capture

import android.location.Location
import io.github.loupgarou911xd.camera.core.media.PhotoJob
import io.github.loupgarou911xd.camera.core.media.PhotoSaver
import io.github.loupgarou911xd.camera.core.media.SaveResult
import io.github.loupgarou911xd.camera.core.settings.AppSettings
import io.github.loupgarou911xd.camera.core.settings.SettingsRepository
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
