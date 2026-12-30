// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.core.camera

import io.github.loupgarou911xd.camera.core.settings.PixelSize
import io.github.loupgarou911xd.camera.core.settings.VideoCodec
import io.github.loupgarou911xd.camera.core.settings.VideoProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class VideoProfilesTest {
    private val uhd = PixelSize(3840, 2160)
    private val fullHd = PixelSize(1920, 1080)
    private val bitRates = mapOf(uhd to 40_000_000, fullHd to 16_000_000)

    @Test
    fun `offers only sizes that both the phone and the lens support`() {
        val profiles = VideoProfiles.select(bitRates, mapOf(fullHd to 30), setOf(30), setOf(VideoCodec.H264))
        assertEquals(listOf(VideoProfile(fullHd, 30, VideoCodec.H264, 16_000_000)), profiles)
    }

    @Test
    fun `60 frames need both a fast enough size and a camera rate`() {
        val fast = mapOf(uhd to 30, fullHd to 60)
        val profiles = VideoProfiles.select(bitRates, fast, setOf(30, 60), setOf(VideoCodec.H264))
        assertEquals(listOf(uhd to 30, fullHd to 60, fullHd to 30), profiles.map { it.size to it.fps })
        assertEquals(24_000_000, profiles[1].bitRate)

        val slowCamera = VideoProfiles.select(bitRates, fast, setOf(30), setOf(VideoCodec.H264))
        assertEquals(listOf(30, 30), slowCamera.map { it.fps })
    }

    @Test
    fun `hevc needs fewer bits`() {
        val profiles = VideoProfiles.select(bitRates, mapOf(fullHd to 30), setOf(30), VideoCodec.entries.toSet())
        assertEquals(mapOf(VideoCodec.H264 to 16_000_000, VideoCodec.HEVC to 9_600_000), profiles.associate { it.codec to it.bitRate })
    }

    @Test
    fun `default is full hd at 30 frames in the format that opens everywhere`() {
        val profiles = VideoProfiles.select(bitRates, mapOf(uhd to 60, fullHd to 60), setOf(30, 60), VideoCodec.entries.toSet())
        assertEquals(VideoProfile(fullHd, 30, VideoCodec.H264, 16_000_000), VideoProfiles.default(profiles))
        assertEquals(uhd, VideoProfiles.default(profiles.filter { it.size == uhd })?.size)
        assertNull(VideoProfiles.default(emptyList()))
    }

    @Test
    fun `chosen quality carries over to a lens with other bit rates`() {
        val lens = VideoProfiles.select(mapOf(uhd to 30_000_000), mapOf(uhd to 60), setOf(30, 60), setOf(VideoCodec.H264))
        val wanted = VideoProfile(uhd, 60, VideoCodec.H264, 60_000_000)
        assertEquals(VideoProfile(uhd, 60, VideoCodec.H264, 45_000_000), VideoProfiles.closest(lens, wanted))
        assertEquals(60, VideoProfiles.closest(lens, wanted.copy(codec = VideoCodec.HEVC))?.fps)
    }

    @Test
    fun `quality that a lens lacks becomes the usual one`() {
        val lens = VideoProfiles.select(bitRates, mapOf(fullHd to 30), setOf(30), VideoCodec.entries.toSet())
        val wanted = VideoProfile(uhd, 60, VideoCodec.HEVC, 1)
        assertEquals(VideoProfiles.default(lens), VideoProfiles.closest(lens, wanted))
        assertEquals(VideoProfiles.default(lens), VideoProfiles.closest(lens, null))
        assertNull(VideoProfiles.closest(emptyList(), wanted))
    }
}
