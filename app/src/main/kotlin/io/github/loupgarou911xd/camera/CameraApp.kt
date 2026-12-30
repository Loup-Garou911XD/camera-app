// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera

import android.app.Application
import android.util.Log
import dagger.hilt.android.HiltAndroidApp
import io.github.loupgarou911xd.camera.core.media.MediaStorage
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

@HiltAndroidApp
class CameraApp : Application() {
    @Inject
    lateinit var storage: MediaStorage

    override fun onCreate() {
        super.onCreate()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                storage.cleanUpOrphans()
            } catch (e: RuntimeException) {
                // Storage can be unavailable at startup. The next start tries again.
                Log.w("CameraApp", "Clean-up skipped: ${e.javaClass.simpleName}")
            }
        }
    }
}
