// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.feature.capture

import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.loupgarou911xd.camera.core.camera.EngineState
import io.github.loupgarou911xd.camera.core.camera.FailureReason
import io.github.loupgarou911xd.camera.core.ui.R as UiR

@Composable
fun CaptureScreen(onOpenSettings: () -> Unit) = CameraPermissionGate {
    val viewModel: CaptureViewModel = hiltViewModel()
    val state by viewModel.state.collectAsStateWithLifecycle()

    LifecycleStartEffect(viewModel) {
        viewModel.onStart()
        onStopOrDispose { viewModel.onStop() }
    }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        val size = state.previewSize
        val lens = state.lens
        if (size != null && lens != null) {
            PreviewSurface(
                size = size,
                sensorOrientation = lens.sensorOrientation,
                onTarget = viewModel::onPreviewTarget,
                modifier = Modifier.align(Alignment.Center),
            )
        }
        (state.engine as? EngineState.Failed)?.let {
            Failure(it.reason, viewModel::onRetry, Modifier.align(Alignment.Center))
        }
        IconButton(
            onClick = onOpenSettings,
            modifier = Modifier.align(Alignment.TopEnd).safeDrawingPadding().padding(8.dp),
        ) {
            Icon(
                painterResource(UiR.drawable.ic_settings),
                contentDescription = stringResource(R.string.settings),
                tint = Color.White,
            )
        }
    }
}

@Composable
private fun Failure(reason: FailureReason, onRetry: () -> Unit, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier.padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(stringResource(messageFor(reason)), color = Color.White, textAlign = TextAlign.Center)
        Button(onClick = onRetry) { Text(stringResource(R.string.retry)) }
    }
}

@StringRes
private fun messageFor(reason: FailureReason) = when (reason) {
    FailureReason.IN_USE -> R.string.failure_in_use
    FailureReason.DISCONNECTED -> R.string.failure_disconnected
    FailureReason.DISABLED -> R.string.failure_disabled
    FailureReason.SESSION_REFUSED -> R.string.failure_session_refused
    FailureReason.DEVICE_ERROR -> R.string.failure_device_error
    FailureReason.NO_PERMISSION -> R.string.failure_no_permission
}
