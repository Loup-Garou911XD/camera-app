// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.feature.capture

import android.graphics.Bitmap
import android.util.Size
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Shows [shots], newest first, without leaving the app. Clips appear as a still picture. */
@Composable
internal fun SessionShots(shots: List<String>, onOpen: (String) -> Unit, onClose: () -> Unit) {
    val newestFirst = shots.asReversed()
    val pager = rememberPagerState { newestFirst.size }
    BackHandler(onBack = onClose)
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        HorizontalPager(pager, Modifier.fillMaxSize(), key = { newestFirst[it] }) { Shot(newestFirst[it]) }
        Row(
            modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth().safeDrawingPadding().padding(16.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TextButton(onClick = onClose) { Text(stringResource(R.string.close), color = Color.White) }
            Text(stringResource(R.string.shot_position, pager.currentPage + 1, newestFirst.size), color = Color.White)
            Button(onClick = { onOpen(newestFirst[pager.currentPage]) }) { Text(stringResource(R.string.unlock_to_open)) }
        }
    }
}

@Composable
private fun Shot(uri: String) {
    val picture = rememberThumbnail(uri, SHOT_PX) ?: return
    Image(
        picture.asImageBitmap(),
        contentDescription = stringResource(R.string.shot),
        contentScale = ContentScale.Fit,
        modifier = Modifier.fillMaxSize(),
    )
}

/** Null while loading, and if the file was deleted or its folder has no previews. */
@Composable
internal fun rememberThumbnail(uri: String, size: Int): Bitmap? {
    val context = LocalContext.current
    val picture by produceState<Bitmap?>(null, uri) {
        value = withContext(Dispatchers.IO) {
            try {
                context.contentResolver.loadThumbnail(uri.toUri(), Size(size, size), null)
            } catch (_: IOException) {
                null
            } catch (_: SecurityException) {
                null
            }
        }
    }
    return picture
}

private const val SHOT_PX = 2048
