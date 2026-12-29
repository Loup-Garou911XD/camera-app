// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.feature.capture

import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.viewinterop.AndroidView
import io.github.loupgarou911xd.camera.core.camera.PreviewTarget
import io.github.loupgarou911xd.camera.core.settings.PixelSize

/** Shows the camera in its true shape. The system turns the picture to match the screen. */
@Composable
fun PreviewSurface(
    size: PixelSize,
    sensorOrientation: Int,
    onTarget: (PreviewTarget?) -> Unit,
    modifier: Modifier = Modifier,
) {
    val currentOnTarget by rememberUpdatedState(onTarget)
    // Reading the configuration makes this run again when the screen turns.
    LocalConfiguration.current
    val screenDegrees = (LocalView.current.display?.rotation ?: 0) * 90
    val sideways = (sensorOrientation - screenDegrees) % 180 != 0
    val ratio = if (sideways) size.height.toFloat() / size.width else size.width.toFloat() / size.height

    AndroidView(
        modifier = modifier.aspectRatio(ratio),
        factory = { context ->
            SurfaceView(context).apply {
                holder.addCallback(object : SurfaceHolder.Callback {
                    override fun surfaceCreated(holder: SurfaceHolder) = Unit

                    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) =
                        currentOnTarget(PreviewTarget(holder.surface, PixelSize(width, height)))

                    override fun surfaceDestroyed(holder: SurfaceHolder) = currentOnTarget(null)
                })
            }
        },
        update = { it.holder.setFixedSize(size.width, size.height) },
    )
}
