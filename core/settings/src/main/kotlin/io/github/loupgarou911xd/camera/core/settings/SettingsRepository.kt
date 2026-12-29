// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.core.settings

import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

interface SettingsRepository {
    val settings: Flow<AppSettings>

    suspend fun update(change: (AppSettings) -> AppSettings)
}

/** Create this once per file: two open stores for the same file fail. */
fun createSettingsRepository(scope: CoroutineScope, file: () -> File): SettingsRepository =
    DataStoreSettingsRepository(settingsDataStore(scope, file))

internal fun settingsDataStore(scope: CoroutineScope, file: () -> File): DataStore<Preferences> =
    PreferenceDataStoreFactory.create(
        corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
        scope = scope,
        produceFile = file,
    )

internal class DataStoreSettingsRepository(val store: DataStore<Preferences>) : SettingsRepository {
    override val settings: Flow<AppSettings> = store.data.map(::read)

    override suspend fun update(change: (AppSettings) -> AppSettings) {
        store.edit { stored -> write(stored, change(read(stored))) }
    }

    private fun read(stored: Preferences): AppSettings {
        val defaults = AppSettings()
        return AppSettings(
            privacy = stored[PRIVACY].toEnum(defaults.privacy),
            saveLocation = stored[SAVE_LOCATION] ?: defaults.saveLocation,
            format = stored[FORMAT].toEnum(defaults.format),
            quality = stored[QUALITY] ?: defaults.quality,
            grid = stored[GRID] ?: defaults.grid,
            level = stored[LEVEL] ?: defaults.level,
            timerSeconds = stored[TIMER] ?: defaults.timerSeconds,
            volumeKeys = stored[VOLUME_KEYS].toEnum(defaults.volumeKeys),
            folderUri = stored[FOLDER],
            video = stored[VIDEO]?.let(::parseProfile),
            stabilize = stored[STABILIZE] ?: defaults.stabilize,
        )
    }

    private fun write(stored: MutablePreferences, settings: AppSettings) {
        stored[PRIVACY] = settings.privacy.name
        stored[SAVE_LOCATION] = settings.saveLocation
        stored[FORMAT] = settings.format.name
        stored[QUALITY] = settings.quality.coerceIn(50, 100)
        stored[GRID] = settings.grid
        stored[LEVEL] = settings.level
        stored[TIMER] = settings.timerSeconds
        stored[VOLUME_KEYS] = settings.volumeKeys.name
        stored.setOrRemove(FOLDER, settings.folderUri)
        stored.setOrRemove(VIDEO, settings.video?.let { Json.encodeToString(it) })
        stored[STABILIZE] = settings.stabilize
    }

    private fun parseProfile(json: String): VideoProfile? = try {
        Json.decodeFromString<VideoProfile>(json)
    } catch (_: SerializationException) {
        null
    }

    private fun MutablePreferences.setOrRemove(key: Preferences.Key<String>, value: String?) {
        if (value == null) remove(key) else this[key] = value
    }

    private inline fun <reified T : Enum<T>> String?.toEnum(default: T): T =
        enumValues<T>().find { it.name == this } ?: default

    private companion object {
        val PRIVACY = stringPreferencesKey("privacy")
        val SAVE_LOCATION = booleanPreferencesKey("save_location")
        val FORMAT = stringPreferencesKey("format")
        val QUALITY = intPreferencesKey("quality")
        val GRID = booleanPreferencesKey("grid")
        val LEVEL = booleanPreferencesKey("level")
        val TIMER = intPreferencesKey("timer_seconds")
        val VOLUME_KEYS = stringPreferencesKey("volume_keys")
        val FOLDER = stringPreferencesKey("folder_uri")
        val VIDEO = stringPreferencesKey("video_profile")
        val STABILIZE = booleanPreferencesKey("stabilize")
    }
}
