// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.core.camera

import io.github.loupgarou911xd.camera.core.settings.PixelSize
import io.github.loupgarou911xd.camera.core.settings.StillFormat
import io.github.loupgarou911xd.camera.core.settings.VideoCodec
import io.github.loupgarou911xd.camera.core.settings.VideoProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class StreamPlannerTest {
    private val video = VideoProfile(PixelSize(3840, 2160), fps = 30, codec = VideoCodec.HEVC, bitRate = 40_000_000)

    @Test
    fun `jpeg photo uses the largest jpeg size and a preview of the same shape`() {
        assertEquals(
            StreamPlan(PixelSize(1440, 1080), PixelSize(4000, 3000), stillIsYuv = false, analysis = null, video = null),
            StreamPlanner.plan(testLens(), CaptureMode.PHOTO, StillFormat.JPEG, null),
        )
    }

    @Test
    fun `other photo formats use the largest yuv size`() {
        val lens = testLens(yuvSizes = listOf(PixelSize(640, 480), PixelSize(3200, 2400)))
        for (format in StillFormat.entries - StillFormat.JPEG) {
            val plan = StreamPlanner.plan(lens, CaptureMode.PHOTO, format, null)
            assertEquals(format.name, PixelSize(3200, 2400) to true, plan.still to plan.stillIsYuv)
        }
    }

    @Test
    fun `other photo formats fall back to jpeg without yuv`() {
        val plan = StreamPlanner.plan(testLens(yuvSizes = emptyList()), CaptureMode.PHOTO, StillFormat.HEIC, null)
        assertEquals(PixelSize(4000, 3000) to false, plan.still to plan.stillIsYuv)
    }

    @Test
    fun `reduced preview is at most 1280x720`() {
        val plan = StreamPlanner.plan(testLens(), CaptureMode.PHOTO, StillFormat.JPEG, null, reduced = true)
        assertEquals(PixelSize(960, 720), plan.preview)
    }

    @Test
    fun `photos use sizes that are too slow for bursts`() {
        val slow = listOf(PixelSize(4096, 3072))
        val lens = testLens(slowJpegSizes = slow, slowYuvSizes = slow)
        for (format in StillFormat.entries) {
            assertEquals(format.name, slow.single(), StreamPlanner.plan(lens, CaptureMode.PHOTO, format, null).still)
        }
    }

    @Test
    fun `reduced photo avoids the slow sizes`() {
        val lens = testLens(slowJpegSizes = listOf(PixelSize(4096, 3072)))
        val plan = StreamPlanner.plan(lens, CaptureMode.PHOTO, StillFormat.JPEG, null, reduced = true)
        assertEquals(PixelSize(4000, 3000), plan.still)
    }

    @Test
    fun `preview uses the closest shape when none match`() {
        val lens = testLens(previewSizes = listOf(PixelSize(1920, 1080), PixelSize(1080, 1080)))
        assertEquals(
            PixelSize(1080, 1080),
            StreamPlanner.plan(lens, CaptureMode.PHOTO, StillFormat.JPEG, null).preview,
        )
    }

    @Test
    fun `scan analyses frames of at most 1280x720 and takes no stills`() {
        assertEquals(
            StreamPlan(PixelSize(1920, 1080), null, stillIsYuv = false, analysis = PixelSize(1280, 720), video = null),
            StreamPlanner.plan(testLens(), CaptureMode.SCAN, StillFormat.JPEG, null),
        )
    }

    @Test
    fun `video uses the profile size and takes no stills`() {
        assertEquals(
            StreamPlan(PixelSize(1920, 1080), null, stillIsYuv = false, analysis = null, video = PixelSize(3840, 2160)),
            StreamPlanner.plan(testLens(), CaptureMode.VIDEO, StillFormat.JPEG, video),
        )
    }

    @Test
    fun `video without a profile is refused`() {
        assertThrows(IllegalArgumentException::class.java) {
            StreamPlanner.plan(testLens(), CaptureMode.VIDEO, StillFormat.JPEG, null)
        }
    }
}
