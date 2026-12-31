// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.core.settings

import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SettingsRepositoryTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val file by lazy { File(folder.root, "settings.preferences_pb") }

    /** Opens the store, runs [block], and closes it so the same file can be opened again. */
    private fun <T> withStore(block: suspend (DataStoreSettingsRepository) -> T): T = runBlocking {
        val job = Job()
        val store = settingsDataStore(CoroutineScope(Dispatchers.IO + job)) { file }
        block(DataStoreSettingsRepository(store)).also { job.cancelAndJoin() }
    }

    @Test
    fun `starts with the private defaults`() {
        val settings = withStore { it.settings.first() }
        assertEquals(AppSettings(), settings)
        assertEquals(PrivacyLevel.PRIVATE, settings.privacy)
    }

    @Test
    fun `every field survives a restart`() {
        val changed = AppSettings(
            privacy = PrivacyLevel.STANDARD,
            saveLocation = true,
            format = StillFormat.HEIC,
            quality = 80,
            grid = true,
            level = true,
            timerSeconds = 10,
            volumeKeys = VolumeKeyAction.ZOOM,
            folderUri = "content://tree/1",
            video = VideoProfile(PixelSize(1920, 1080), fps = 60, codec = VideoCodec.HEVC, bitRate = 20_000_000),
            stabilize = false,
            raw = RawChoice.WITH_PHOTO,
            rawExplained = true,
            histogram = true,
            peaking = true,
            zebra = true,
            autoLevel = true,
            series = SeriesKind.STAR_TRAILS,
            exposureShots = 7,
            exposureStep = ExposureStep.HALF,
            focusShots = 10,
            trailMinutes = 0,
            keepTrailShots = true,
            headsetShutter = false,
            merge = MergeChoice.OFF,
        )
        withStore { repository -> repository.update { changed } }
        assertEquals(changed, withStore { it.settings.first() })
    }

    @Test
    fun `optional fields can be cleared`() {
        withStore { repository -> repository.update { it.copy(folderUri = "content://tree/1") } }
        withStore { repository -> repository.update { it.copy(folderUri = null) } }
        assertEquals(null, withStore { it.settings.first().folderUri })
    }

    @Test
    fun `corrupt file gives the defaults`() {
        file.writeBytes(ByteArray(64) { 0xFF.toByte() })
        assertEquals(AppSettings(), withStore { it.settings.first() })
    }

    @Test
    fun `unknown value resets only that field`() {
        withStore { repository -> repository.update { it.copy(grid = true, format = StillFormat.PNG) } }
        withStore { repository -> repository.store.edit { it[stringPreferencesKey("format")] = "RETIRED" } }
        assertEquals(AppSettings(grid = true), withStore { it.settings.first() })
    }

    /** Before HDR shared the button, night photos could only be on, off or automatic. */
    @Test
    fun `the old choice for night photos is kept`() {
        for ((old, new) in listOf("ON" to MergeChoice.NIGHT, "AUTO" to MergeChoice.AUTO, "OFF" to MergeChoice.OFF)) {
            withStore { repository -> repository.store.edit { it[stringPreferencesKey("night")] = old } }
            assertEquals(old, new, withStore { it.settings.first() }.merge)
        }
        for (choice in MergeChoice.entries) {
            withStore { repository -> repository.update { it.copy(merge = choice) } }
            assertEquals(choice, withStore { it.settings.first() }.merge)
        }
    }

    @Test
    fun `impossible series settings become the defaults`() {
        val odd = AppSettings(exposureShots = 4, focusShots = 40, trailMinutes = 7)
        withStore { repository -> repository.update { odd } }
        assertEquals(AppSettings(), withStore { it.settings.first() })
    }

    @Test
    fun `quality is kept between 50 and 100`() {
        withStore { repository -> repository.update { it.copy(quality = 5) } }
        assertEquals(50, withStore { it.settings.first().quality })
        withStore { repository -> repository.update { it.copy(quality = 500) } }
        assertEquals(100, withStore { it.settings.first().quality })
    }
}
