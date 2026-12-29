// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera

import android.content.Context
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import io.github.loupgarou911xd.camera.core.camera.CameraEngine
import io.github.loupgarou911xd.camera.core.camera.QuirkRegistry
import io.github.loupgarou911xd.camera.core.camera.camera2.Camera2Engine
import io.github.loupgarou911xd.camera.core.settings.SettingsRepository
import io.github.loupgarou911xd.camera.core.settings.createSettingsRepository
import java.io.File
import javax.inject.Singleton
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
}
