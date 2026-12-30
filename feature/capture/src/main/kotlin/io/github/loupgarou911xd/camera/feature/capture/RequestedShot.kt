// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.feature.capture

import android.graphics.Bitmap
import android.media.ThumbnailUtils
import android.util.Size
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.io.File
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Takes one photo or clip for another app and hands it to [onUse] once the user agrees. */
@Composable
fun RequestedShot(viewModel: CaptureViewModel, onUse: (File) -> Unit) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val shot = state.lastShot
    if (shot == null) {
        CaptureScreen(onOpenSettings = null, viewModel = viewModel)
    } else {
        Review(File(checkNotNull(shot.toUri().path)), onRetake = viewModel::forgetShots, onUse = onUse)
    }
}

@Composable
private fun Review(file: File, onRetake: () -> Unit, onUse: (File) -> Unit) {
    var used by remember { mutableStateOf(false) }
    val picture by produceState<Bitmap?>(null, file) {
        value = withContext(Dispatchers.IO) {
            try {
                val size = Size(REVIEW_PX, REVIEW_PX)
                if (file.extension == "mp4") {
                    ThumbnailUtils.createVideoThumbnail(file, size, null)
                } else {
                    ThumbnailUtils.createImageThumbnail(file, size, null)
                }
            } catch (_: IOException) {
                null
            }
        }
    }
    Column(Modifier.fillMaxSize().background(Color.Black).safeDrawingPadding()) {
        Row(Modifier.weight(1f).fillMaxWidth()) {
            picture?.let {
                Image(
                    it.asImageBitmap(),
                    contentDescription = stringResource(R.string.shot),
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
        Row(Modifier.fillMaxWidth().padding(16.dp), horizontalArrangement = Arrangement.SpaceBetween) {
            TextButton(onClick = onRetake, enabled = !used) {
                Text(stringResource(R.string.retake), color = Color.White)
            }
            Button(
                onClick = {
                    used = true
                    onUse(file)
                },
                enabled = !used,
            ) { Text(stringResource(R.string.use)) }
        }
    }
}

private const val REVIEW_PX = 1600
