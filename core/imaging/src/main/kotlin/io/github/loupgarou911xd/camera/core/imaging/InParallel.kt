// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.core.imaging

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

/** Splits [height] rows over all cores. More parts than cores, because phones have fast and slow ones. */
internal suspend fun inRows(height: Int, block: (IntRange) -> Unit) = coroutineScope {
    val parts = minOf(height, Runtime.getRuntime().availableProcessors() * 4)
    for (part in 0 until parts) {
        val rows = (height.toLong() * part / parts).toInt() until (height.toLong() * (part + 1) / parts).toInt()
        launch(Dispatchers.Default) { block(rows) }
    }
}
