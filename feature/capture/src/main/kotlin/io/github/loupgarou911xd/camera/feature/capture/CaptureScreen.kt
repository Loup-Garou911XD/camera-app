// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.feature.capture

import android.content.ActivityNotFoundException
import android.content.Intent
import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.net.toUri
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle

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
