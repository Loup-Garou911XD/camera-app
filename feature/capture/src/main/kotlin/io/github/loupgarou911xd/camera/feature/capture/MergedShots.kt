// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.feature.capture

import io.github.loupgarou911xd.camera.core.camera.CapturedFrame
import io.github.loupgarou911xd.camera.core.camera.ImageData
import io.github.loupgarou911xd.camera.core.imaging.AreaBrightness
import io.github.loupgarou911xd.camera.core.imaging.Brightness
import io.github.loupgarou911xd.camera.core.imaging.Merger
import io.github.loupgarou911xd.camera.core.imaging.Pyramid
import io.github.loupgarou911xd.camera.core.imaging.ToneCurve
import io.github.loupgarou911xd.camera.core.imaging.YuvPicture
import io.github.loupgarou911xd.camera.core.imaging.sharpness
import io.github.loupgarou911xd.camera.core.imaging.suitableGain
import io.github.loupgarou911xd.camera.core.media.PhotoSource
import kotlin.time.Duration
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withContext

/** Makes one picture of several shots. Tests replace it, because shots need a real camera. */
interface ShotMerge {
    /** How long each shot of the last night photo took if merging was slower than the shutter, for all screens. */
    val shotTime: MutableStateFlow<Duration?>

    /** With [majority], most shots decide where something moved, instead of the one the others are laid over. */
    fun begin(majority: Boolean = false): ShotStack
}

/** How a merged picture is brightened. */
sealed interface Look {
    /** [gain] times as bright, or up to [mostGain] times if it is still very dark. */
    data class Night(val gain: Float, val mostGain: Float) : Look

    /** Dark areas get back the [stops] that the shots were darker. */
    data class Hdr(val stops: Int) : Look
}

interface ShotStack {
    val shots: Int

    /** Takes over [frame] and closes it as soon as it is no longer needed. */
    suspend fun add(frame: CapturedFrame)

    /** The merged photo. The rest of the work is done when it is saved. */
    fun picture(look: Look): PhotoSource

    /** Lets go of everything if there will be no photo. */
    fun discard()
}

/** Lays the shots over the sharpest of the first three. */
class MergedShots : ShotMerge {
    override val shotTime = MutableStateFlow<Duration?>(null)

    override fun begin(majority: Boolean): ShotStack = Stack(majority)

    private class Shot(val frame: CapturedFrame, val picture: YuvPicture, val pyramid: Pyramid)

    private class Stack(private val majority: Boolean) : ShotStack {
        private val waiting = mutableListOf<Shot>()
        private var merger: Merger? = null
        private var spare: Pyramid? = null

        override val shots get() = waiting.size + (merger?.shots ?: 0)

        override suspend fun add(frame: CapturedFrame) = withContext(Dispatchers.Default) {
            var isKept = false
            try {
                val picture = (frame.photo as? ImageData.Yuv)?.picture() ?: return@withContext
                val pyramid = Pyramid.of(picture, unused = spare)
                spare = null
                val current = merger
                if (current != null) {
                    current.add(picture, pyramid)
                    spare = pyramid
                } else {
                    waiting += Shot(frame, picture, pyramid)
                    isKept = true
                    if (waiting.size == CHOICE) start()
                }
            } finally {
                if (!isKept) frame.close()
            }
        }

        private suspend fun start(): Merger {
            val base = waiting.maxBy { sharpness(it.pyramid) }
            val merger = Merger(base.picture, base.pyramid, majority)
            for (shot in waiting) if (shot !== base) merger.add(shot.picture, shot.pyramid)
            // A base without any others is read only when the merge is finished.
            if (waiting.size > 1) {
                this.merger = merger
                release()
            }
            return merger
        }

        override fun picture(look: Look) = PhotoSource.Made(
            make = {
                withContext(Dispatchers.Default) {
                    // The last step needs memory of its own.
                    spare = null
                    val merged = (merger ?: start()).finish()
                    merger = null
                    val finish = when (look) {
                        is Look.Night -> ToneCurve.gamma(NIGHT_GAMMA).let { Brightness(merged, it, suitableGain(merged, it, look.gain, look.mostGain)) }
                        is Look.Hdr -> AreaBrightness.of(merged, ToneCurve.srgb(), look.stops)
                    }
                    object : PhotoSource.Rows {
                        override val width = merged.width
                        override val height = merged.height

                        override fun row(y: Int, argb: IntArray) = finish.row(y, argb)
                    }
                }
            },
            onClose = ::discard,
        )

        private fun release() {
            waiting.forEach { it.frame.close() }
            waiting.clear()
        }

        override fun discard() {
            release()
            merger = null
            spare = null
        }
    }

    private companion object {
        const val CHOICE = 3

        /** Cameras do not tell their curve reliably, but all of them are close to this one. */
        const val NIGHT_GAMMA = 2.2f
    }
}

/** The same picture, readable until the frame is closed. */
internal fun ImageData.Yuv.picture(): YuvPicture {
    val (y, u, v) = planes
    return YuvPicture(image.width, image.height, y.buffer, y.rowStride, u.buffer, v.buffer, u.rowStride, u.pixelStride)
}
