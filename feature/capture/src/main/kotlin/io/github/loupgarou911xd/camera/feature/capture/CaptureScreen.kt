// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.feature.capture

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.net.toUri
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.loupgarou911xd.camera.core.camera.CaptureMode

@Composable
fun CaptureScreen(onOpenSettings: () -> Unit) = CameraPermissionGate {
    val viewModel: CaptureViewModel = hiltViewModel()
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current

    LifecycleStartEffect(viewModel) {
        viewModel.onStart()
        onStopOrDispose { viewModel.onStop() }
    }
    DeviceRotationEffect(viewModel::onDeviceRotation)
    if (state.mode == CaptureMode.VIDEO) MicrophoneRequest()

    CaptureContent(
        state = state,
        actions = viewModel,
        onOpenSettings = onOpenSettings,
        onOpenLastShot = { uri ->
            val view = Intent(Intent.ACTION_VIEW, uri.toUri()).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            try {
                context.startActivity(view)
            } catch (_: ActivityNotFoundException) {
                Toast.makeText(context, R.string.no_photo_viewer, Toast.LENGTH_LONG).show()
            }
        },
        preview = { modifier ->
            val size = state.previewSize
            val lens = state.lens
            if (size != null && lens != null) {
                PreviewSurface(size, lens.sensorOrientation, viewModel::onPreviewTarget, modifier)
            }
        },
    )
}

/** Asks once. Without the microphone, clips are recorded without sound. */
@Composable
private fun MicrophoneRequest() {
    val context = LocalContext.current
    var asked by rememberSaveable { mutableStateOf(false) }
    val request = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    LaunchedEffect(Unit) {
        val permission = Manifest.permission.RECORD_AUDIO
        if (!asked && context.checkSelfPermission(permission) != PackageManager.PERMISSION_GRANTED) {
            asked = true
            request.launch(permission)
        }
    }
}
