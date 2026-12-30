// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.core.camera

import io.github.loupgarou911xd.camera.core.settings.PixelSize
import io.github.loupgarou911xd.camera.core.settings.VideoCodec
import io.github.loupgarou911xd.camera.core.settings.VideoProfile

object VideoProfiles {
    private val RATES = listOf(60, 30)
    private val FULL_HD = PixelSize(1920, 1080)

    /**
     * Combines what the phone can encode with what a lens can deliver, best first. [bitRates] are for
     * H.264 at 30 frames, [fastest] is the most frames per second at each size, and [cameraRates]
     * are the frame rates the camera can hold.
     */
    fun select(
        bitRates: Map<PixelSize, Int>,
        fastest: Map<PixelSize, Int>,
        cameraRates: Set<Int>,
        codecs: Set<VideoCodec>,
    ): List<VideoProfile> = buildList {
        for ((size, bitRate) in bitRates.entries.sortedByDescending { it.key.width.toLong() * it.key.height }) {
            for (fps in RATES) {
                if (fps !in cameraRates || (fastest[size] ?: 0) < fps) continue
                val atRate = if (fps > 30) bitRate / 2 * 3 else bitRate
                for (codec in VideoCodec.entries.filter { it in codecs }) {
                    add(VideoProfile(size, fps, codec, if (codec == VideoCodec.HEVC) atRate / 5 * 3 else atRate))
                }
            }
        }
    }

    /** The same quality on another lens, where the bit rate or format may differ. */
    fun closest(profiles: List<VideoProfile>, wanted: VideoProfile?): VideoProfile? {
        val sameQuality = profiles.filter { it.size == wanted?.size && it.fps == wanted.fps }
        return sameQuality.find { it.codec == wanted?.codec } ?: sameQuality.firstOrNull() ?: default(profiles)
    }

    fun default(profiles: List<VideoProfile>): VideoProfile? {
        val usual = profiles.filter { it.fps == 30 && it.codec == VideoCodec.H264 }
        return usual.find { it.size == FULL_HD } ?: usual.firstOrNull() ?: profiles.firstOrNull()
    }
}
