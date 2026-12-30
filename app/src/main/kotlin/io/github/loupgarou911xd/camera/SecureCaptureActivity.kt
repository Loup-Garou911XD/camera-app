// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera

import android.app.KeyguardManager
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import dagger.hilt.android.AndroidEntryPoint
import io.github.loupgarou911xd.camera.core.ui.CameraTheme
import io.github.loupgarou911xd.camera.feature.capture.CaptureScreen
import io.github.loupgarou911xd.camera.feature.scan.ScanResults

/**
 * The camera above the lock screen, for whoever holds the phone. It shows only what was taken since
 * it opened, and ends as soon as it leaves the screen so that the next person starts with nothing.
 */
@AndroidEntryPoint
class SecureCaptureActivity : ComponentActivity() {
    private var isUnlocking = false
    private var isVisible = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setShowWhenLocked(true)
        enableEdgeToEdge()
        setContent {
            CameraTheme {
                CaptureScreen(
                    onOpenSettings = {
                        whenUnlocked {
                            startActivity(MainActivity.settingsIntent(this))
                            finish()
                        }
                    },
                    whenUnlocked = ::whenUnlocked,
                )
                ScanResults(whenUnlocked = ::whenUnlocked)
            }
        }
    }

    override fun onStart() {
        super.onStart()
        isVisible = true
    }

    override fun onStop() {
        super.onStop()
        isVisible = false
        // The unlock screen can cover this one while it waits for the PIN.
        if (!isUnlocking && !isChangingConfigurations) finish()
    }

    /** Runs [action] only after the owner has unlocked the phone. */
    private fun whenUnlocked(action: () -> Unit) {
        val keyguard = getSystemService(KeyguardManager::class.java)
        if (!keyguard.isKeyguardLocked) return action()
        isUnlocking = true
        keyguard.requestDismissKeyguard(
            this,
            object : KeyguardManager.KeyguardDismissCallback() {
                override fun onDismissSucceeded() {
                    isUnlocking = false
                    action()
                }

                override fun onDismissCancelled() = gaveUp()

                override fun onDismissError() = gaveUp()
            },
        )
    }

    private fun gaveUp() {
        isUnlocking = false
        if (!isVisible) finish()
    }
}
