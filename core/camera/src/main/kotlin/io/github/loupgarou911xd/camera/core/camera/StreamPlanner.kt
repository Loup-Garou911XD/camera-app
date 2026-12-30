// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.core.camera

import io.github.loupgarou911xd.camera.core.settings.PixelSize
import io.github.loupgarou911xd.camera.core.settings.StillFormat
import io.github.loupgarou911xd.camera.core.settings.VideoProfile
import kotlin.math.abs

data class StreamPlan(
    val preview: PixelSize,
    val still: PixelSize?,
    val stillIsYuv: Boolean,
    val analysis: PixelSize?,
    val video: PixelSize?,
)

/** Picks output sizes that Android guarantees can run together, even on basic cameras. */
object StreamPlanner {
    private const val SAME_ASPECT = 0.02f
    private val FULL_HD = PixelSize(1920, 1080)
    private val HD = PixelSize(1280, 720)

    fun plan(
        lens: LensCapabilities,
        mode: CaptureMode,
        format: StillFormat,
        profile: VideoProfile?,
        reduced: Boolean = false,
    ): StreamPlan {
        val limit = if (reduced) HD else FULL_HD
        return when (mode) {
            CaptureMode.PHOTO -> {
                val useYuv = format != StillFormat.JPEG && lens.yuvSizes.isNotEmpty()
                val usual = if (useYuv) lens.yuvSizes else lens.jpegSizes
                val slow = if (useYuv) lens.slowYuvSizes else lens.slowJpegSizes
                val still = (if (reduced) usual else usual + slow).maxBy { it.area }
                StreamPlan(previewFor(lens, still, limit), still, useYuv, analysis = null, video = null)
            }

            CaptureMode.SCAN -> {
                val analysis = analysisSize(lens)
                StreamPlan(previewFor(lens, analysis ?: HD, limit), null, false, analysis, video = null)
            }

            CaptureMode.VIDEO -> {
                val video = requireNotNull(profile) { "Video mode needs a profile" }.size
                StreamPlan(previewFor(lens, video, limit), null, false, analysis = null, video = video)
            }
        }
    }

    /** The pictures that codes are read from, or null if the lens cannot provide any. */
    fun analysisSize(lens: LensCapabilities): PixelSize? =
        lens.yuvSizes.filter { it.fitsIn(HD) }.maxByOrNull { it.area }

    private fun previewFor(lens: LensCapabilities, output: PixelSize, limit: PixelSize): PixelSize {
        val candidates = lens.previewSizes.filter { it.fitsIn(limit) }
            .ifEmpty { listOf(lens.previewSizes.minBy { it.area }) }
        val matching = candidates.filter { abs(it.aspect - output.aspect) <= SAME_ASPECT }
        return matching.maxByOrNull { it.area }
            ?: candidates.minBy { abs(it.aspect - output.aspect) }
    }

    private val PixelSize.area get() = width.toLong() * height
    private val PixelSize.aspect get() = width.toFloat() / height

    private fun PixelSize.fitsIn(limit: PixelSize) =
        maxOf(width, height) <= limit.width && minOf(width, height) <= limit.height
}
