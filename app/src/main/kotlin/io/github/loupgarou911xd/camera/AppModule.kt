// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Environment
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import io.github.loupgarou911xd.camera.core.camera.CameraEngine
import io.github.loupgarou911xd.camera.core.camera.QuirkRegistry
import io.github.loupgarou911xd.camera.core.camera.camera2.Camera2Engine
import io.github.loupgarou911xd.camera.core.media.AndroidDngWriter
import io.github.loupgarou911xd.camera.core.media.AndroidImageEncoder
import io.github.loupgarou911xd.camera.core.media.AndroidMediaStorage
import io.github.loupgarou911xd.camera.core.media.FileNamer
import io.github.loupgarou911xd.camera.core.media.ImageEncoder
import io.github.loupgarou911xd.camera.core.media.MediaStorage
import io.github.loupgarou911xd.camera.core.media.PendingVideoSaver
import io.github.loupgarou911xd.camera.core.media.PhotoSaver
import io.github.loupgarou911xd.camera.core.media.QueuedPhotoSaver
import io.github.loupgarou911xd.camera.core.media.VideoSaver
import io.github.loupgarou911xd.camera.core.settings.SettingsRepository
import io.github.loupgarou911xd.camera.core.settings.createSettingsRepository
import io.github.loupgarou911xd.camera.feature.capture.AndroidLocationSource
import io.github.loupgarou911xd.camera.feature.capture.AndroidSeriesHost
import io.github.loupgarou911xd.camera.feature.capture.LocationSource
import io.github.loupgarou911xd.camera.feature.capture.JoinedShots
import io.github.loupgarou911xd.camera.feature.capture.MergedShots
import io.github.loupgarou911xd.camera.feature.capture.Microphone
import io.github.loupgarou911xd.camera.feature.capture.SeriesHost
import io.github.loupgarou911xd.camera.feature.capture.ShotJoin
import io.github.loupgarou911xd.camera.feature.capture.ShotMerge
import java.io.File
import java.time.Clock
import javax.inject.Singleton
import kotlin.time.TimeSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

@Module
@InstallIn(SingletonComponent::class)
object AppModule {
    @Provides
    fun quirks(): QuirkRegistry = QuirkRegistry.Default

    @Provides
    @Singleton
    fun engine(@ApplicationContext context: Context, quirks: QuirkRegistry): CameraEngine =
        Camera2Engine(context, quirks)

    @Provides
    @Singleton
    fun settings(@ApplicationContext context: Context): SettingsRepository =
        createSettingsRepository(CoroutineScope(Dispatchers.IO + SupervisorJob())) {
            File(context.filesDir, "settings.preferences_pb")
        }

    @Provides
    @Singleton
    fun imageEncoder(@ApplicationContext context: Context) = AndroidImageEncoder(context)

    @Provides
    fun anyEncoder(encoder: AndroidImageEncoder): ImageEncoder = encoder

    @Provides
    @Singleton
    fun shotMerge(): ShotMerge = MergedShots()

    @Provides
    fun shotJoin(): ShotJoin = JoinedShots()

    @Provides
    fun time(): TimeSource = TimeSource.Monotonic

    @Provides
    fun seriesHost(@ApplicationContext context: Context): SeriesHost = AndroidSeriesHost(context)

    @Provides
    @Singleton
    fun storage(@ApplicationContext context: Context): MediaStorage =
        AndroidMediaStorage(context.contentResolver, unfinished = File(context.filesDir, "unfinished"))

    @Provides
    @Singleton
    fun photoSaver(encoder: AndroidImageEncoder, storage: MediaStorage): PhotoSaver = QueuedPhotoSaver(
        scope = CoroutineScope(Dispatchers.Default + SupervisorJob()),
        encoder = encoder,
        storage = storage,
        namer = FileNamer(Clock.systemDefaultZone()),
        dng = AndroidDngWriter(),
    )

    @Provides
    @Singleton
    fun videoSaver(storage: MediaStorage): VideoSaver = PendingVideoSaver(
        scope = CoroutineScope(Dispatchers.Default + SupervisorJob()),
        storage = storage,
        namer = FileNamer(Clock.systemDefaultZone()),
        freeBytes = { Environment.getExternalStorageDirectory().usableSpace },
    )

    @Provides
    fun location(@ApplicationContext context: Context): LocationSource = AndroidLocationSource(context)

    @Provides
    fun microphone(@ApplicationContext context: Context) = Microphone {
        context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
    }
}
