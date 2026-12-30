// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import dagger.hilt.android.AndroidEntryPoint
import io.github.loupgarou911xd.camera.core.ui.CameraTheme
import io.github.loupgarou911xd.camera.feature.capture.CaptureScreen
import io.github.loupgarou911xd.camera.feature.scan.ScanResults
import io.github.loupgarou911xd.camera.feature.settings.SettingsScreen

@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            CameraTheme {
                val navigation = rememberNavController()
                NavHost(navigation, startDestination = "capture") {
                    composable("capture") {
                        CaptureScreen(onOpenSettings = { navigation.navigate("settings") { launchSingleTop = true } })
                        ScanResults()
                    }
                    composable("settings") { SettingsScreen(onBack = navigation::popBackStack) }
                }
            }
        }
    }
}
