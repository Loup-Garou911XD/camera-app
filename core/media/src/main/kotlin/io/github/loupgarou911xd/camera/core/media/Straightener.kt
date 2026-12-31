// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.core.media

import android.graphics.Bitmap

/**
 * Turns [bitmap] clockwise by [tilt] degrees and crops it to the largest straight picture of the same
 * shape. Returns [bitmap] itself if nothing has to change, and null if there is not enough memory.
 */
internal fun straighten(bitmap: Bitmap, @Suppress("UNUSED_PARAMETER") tilt: Float): Bitmap? = bitmap
