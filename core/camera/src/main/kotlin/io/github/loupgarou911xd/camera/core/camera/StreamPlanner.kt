// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.core.camera

import io.github.loupgarou911xd.camera.core.settings.PixelSize
import io.github.loupgarou911xd.camera.core.settings.RawChoice
import io.github.loupgarou911xd.camera.core.settings.StillFormat
import kotlin.math.abs

data class StreamPlan(
    val preview: PixelSize,
    val still: PixelSize?,
    val stillIsYuv: Boolean,
    val raw: PixelSize?,
    val analysis: PixelSize?,
    val video: PixelSize?,
)

/** Picks outputs that can run together. Android guarantees all combinations except RAW, a photo and live frames. */
object StreamPlanner {
    private const val SAME_ASPECT = 0.02f
    private val FULL_HD = PixelSize(1920, 1080)
    private val HD = PixelSize(1280, 720)
    private val VGA = PixelSize(640, 480)

    /** What to try, best first. Each plan gives up one more thing than the one before it. */
    fun plans(lens: LensCapabilities, config: SessionConfig): List<StreamPlan> = when (config.mode) {
        CaptureMode.PHOTO, CaptureMode.PRO -> photoPlans(lens, config)

        // The size alone decides here. Whether a lens is fit for a turn is up to those who offer the mode.
        CaptureMode.PANORAMA -> lens.turnSize?.let { mergingPlans(lens, config, it) } ?: photoPlans(lens, config)

        CaptureMode.SCAN -> {
            val analysis = analysisSize(lens)
            withSmallerPreview { limit ->
                StreamPlan(previewFor(lens, analysis ?: HD, limit), null, false, null, analysis, video = null)
            }
        }

        CaptureMode.VIDEO -> {
            val video = requireNotNull(config.video) { "Video mode needs a profile" }.size
            withSmallerPreview { limit ->
                StreamPlan(previewFor(lens, video, limit), null, false, null, analysis = null, video = video)
            }
        }
    }

    private fun mergingPlans(lens: LensCapabilities, config: SessionConfig, still: PixelSize): List<StreamPlan> {
        fun plan(live: Boolean, limit: PixelSize): StreamPlan {
            val preview = previewFor(lens, still, limit)
            return StreamPlan(preview, still, true, null, if (live) liveSize(lens, preview) else null, video = null)
        }
        return listOfNotNull(
            if (config.liveFrames) plan(live = true, FULL_HD) else null,
            plan(live = false, FULL_HD),
            plan(live = false, HD),
            // Better an ordinary photo than no camera.
            photoPlans(lens, config.copy(forMerging = false, liveFrames = false, format = StillFormat.JPEG)).last(),
        )
    }

    private fun photoPlans(lens: LensCapabilities, config: SessionConfig): List<StreamPlan> {
        val mergeSize = lens.mergeSize
        if (config.forMerging && config.mode == CaptureMode.PHOTO && lens.canMerge && mergeSize != null) {
            return mergingPlans(lens, config, mergeSize)
        }
        if (config.liveFrames && config.liveFramesOptional) {
            return photoPlans(lens, config.copy(liveFramesOptional = false)).take(1) +
                photoPlans(lens, config.copy(liveFrames = false))
        }
        val raw = lens.rawSize.takeIf { config.mode == CaptureMode.PRO && config.raw != RawChoice.OFF }
        val takesPhoto = raw == null || config.raw != RawChoice.ONLY

        fun plan(yuv: Boolean, live: Boolean, reduced: Boolean = false): StreamPlan {
            val usual = if (yuv) lens.yuvSizes else lens.jpegSizes
            val slow = if (yuv) lens.slowYuvSizes else lens.slowJpegSizes
            val still = if (takesPhoto) (if (reduced) usual else usual + slow).maxBy { it.area } else null
            val preview = previewFor(lens, still ?: raw!!, if (reduced) HD else FULL_HD)
            return StreamPlan(preview, still, yuv, raw, if (live) liveSize(lens, preview) else null, video = null)
        }

        val prefersYuv = takesPhoto && config.format != StillFormat.JPEG && lens.yuvSizes.isNotEmpty()
        val live = config.liveFrames
        // Next to other outputs, only a JPEG is guaranteed. It is converted afterwards.
        val yuvAlways = prefersYuv && raw == null && !live
        return listOfNotNull(
            plan(prefersYuv, live),
            if (prefersYuv && !yuvAlways) plan(yuv = false, live) else null,
            if (live) plan(yuv = false, live = false) else null,
            plan(yuvAlways, live = false, reduced = true),
        )
    }

    private fun withSmallerPreview(plan: (PixelSize) -> StreamPlan) = listOf(plan(FULL_HD), plan(HD))

    /** Small enough to look at many times a second. */
    private fun liveSize(lens: LensCapabilities, preview: PixelSize): PixelSize? =
        lens.yuvSizes.filter { it.fitsIn(VGA) && abs(it.aspect - preview.aspect) <= SAME_ASPECT }.maxByOrNull { it.area }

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
