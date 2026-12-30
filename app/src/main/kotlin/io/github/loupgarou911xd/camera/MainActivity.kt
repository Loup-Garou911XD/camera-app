// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.provider.MediaStore
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.LaunchedEffect
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import dagger.hilt.android.AndroidEntryPoint
import io.github.loupgarou911xd.camera.core.camera.CaptureMode
import io.github.loupgarou911xd.camera.core.ui.CameraTheme
import io.github.loupgarou911xd.camera.feature.capture.CaptureScreen
import io.github.loupgarou911xd.camera.feature.scan.ScanResults
import io.github.loupgarou911xd.camera.feature.settings.SettingsScreen

@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val wantsVideo = intent.action == MediaStore.INTENT_ACTION_VIDEO_CAMERA
        val startMode = if (wantsVideo) CaptureMode.VIDEO else CaptureMode.PHOTO
        setContent {
            CameraTheme {
                val navigation = rememberNavController()
                LaunchedEffect(Unit) {
                    val wantsSettings = intent.getBooleanExtra(OPEN_SETTINGS, false)
                    if (wantsSettings && savedInstanceState == null) navigation.navigate("settings")
                }
                NavHost(navigation, startDestination = "capture") {
                    composable("capture") {
                        CaptureScreen(
                            onOpenSettings = { navigation.navigate("settings") { launchSingleTop = true } },
                            startMode = startMode,
                        )
                        ScanResults()
                    }
                    composable("settings") { SettingsScreen(onBack = navigation::popBackStack) }
                }
            }
        }
    }

    companion object {
        private const val OPEN_SETTINGS = "open_settings"

        fun settingsIntent(context: Context): Intent = Intent(context, MainActivity::class.java)
            .putExtra(OPEN_SETTINGS, true)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
    }
}
