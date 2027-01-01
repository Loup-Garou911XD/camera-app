// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.core.camera

import io.github.loupgarou911xd.camera.core.settings.PixelSize
import io.github.loupgarou911xd.camera.core.settings.RawChoice
import io.github.loupgarou911xd.camera.core.settings.StillFormat
import io.github.loupgarou911xd.camera.core.settings.VideoCodec
import io.github.loupgarou911xd.camera.core.settings.VideoProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class StreamPlannerTest {
    private val video = VideoProfile(PixelSize(3840, 2160), fps = 30, codec = VideoCodec.HEVC, bitRate = 40_000_000)

    private fun plans(
        lens: LensCapabilities,
        mode: CaptureMode,
        format: StillFormat,
        profile: VideoProfile? = null,
        raw: RawChoice = RawChoice.OFF,
        liveFrames: Boolean = false,
    ) = StreamPlanner.plans(lens, SessionConfig(lens.id, mode, format, profile, raw = raw, liveFrames = liveFrames))

    private fun plan(
        lens: LensCapabilities,
        mode: CaptureMode,
        format: StillFormat,
        profile: VideoProfile?,
        reduced: Boolean = false,
    ) = plans(lens, mode, format, profile).also { assertEquals(2, it.size) }[if (reduced) 1 else 0]

    @Test
    fun `raw, photo and live frames give up one thing at a time`() {
        val full = StreamPlan(
            preview = PixelSize(1440, 1080),
            still = PixelSize(4000, 3000),
            stillIsYuv = true,
            raw = PixelSize(4032, 3024),
            analysis = PixelSize(640, 480),
            video = null,
        )
        assertEquals(
            listOf(
                full,
                full.copy(stillIsYuv = false),
                full.copy(stillIsYuv = false, analysis = null),
                full.copy(stillIsYuv = false, analysis = null, preview = PixelSize(960, 720)),
            ),
            plans(testLens(), CaptureMode.PRO, StillFormat.HEIC, raw = RawChoice.WITH_PHOTO, liveFrames = true),
        )
    }

    @Test
    fun `optional live frames are given up before anything of the photo`() {
        val lens = testLens()
        for (format in StillFormat.entries) {
            val config = SessionConfig(lens.id, CaptureMode.PHOTO, format, video = null)
            val without = StreamPlanner.plans(lens, config)
            val optional = StreamPlanner.plans(lens, config.copy(liveFrames = true, liveFramesOptional = true))
            assertEquals("$format", without, optional.drop(1))
            assertEquals("$format", without.first(), optional.first().copy(analysis = null))
            assertEquals(PixelSize(640, 480), optional.first().analysis)
        }
    }

    @Test
    fun `raw only takes no photo`() {
        val plans = plans(testLens(), CaptureMode.PRO, StillFormat.HEIC, raw = RawChoice.ONLY)
        assertEquals(listOf(null, null), plans.map { it.still })
        assertEquals(PixelSize(4032, 3024), plans.first().raw)
        assertEquals(PixelSize(1440, 1080), plans.first().preview)
    }

    @Test
    fun `raw is only for pro and for lenses that have it`() {
        val photo = plans(testLens(), CaptureMode.PHOTO, StillFormat.JPEG, raw = RawChoice.WITH_PHOTO)
        val without = plans(testLens().copy(rawSize = null), CaptureMode.PRO, StillFormat.JPEG, raw = RawChoice.ONLY)
        for (plan in photo + without) {
            assertEquals(null, plan.raw)
            assertEquals(PixelSize(4000, 3000), plan.still)
        }
    }

    private fun mergingPlans(lens: LensCapabilities, format: StillFormat = StillFormat.JPEG, liveFrames: Boolean = false) =
        StreamPlanner.plans(
            lens,
            SessionConfig(lens.id, CaptureMode.PHOTO, format, video = null, liveFrames = liveFrames, forMerging = true),
        )

    @Test
    fun `merging needs uncompressed photos, whatever the format`() {
        for (format in StillFormat.entries) {
            val plans = mergingPlans(testLens(), format)
            assertEquals(StreamPlan(PixelSize(1440, 1080), PixelSize(4000, 3000), true, null, null, null), plans.first())
            // An ordinary photo is better than no camera.
            assertEquals(false, plans.last().stillIsYuv)
            assertEquals(1, plans.count { !it.stillIsYuv })
        }
    }

    @Test
    fun `merging gives up live frames before uncompressed photos`() {
        val plans = mergingPlans(testLens(), liveFrames = true)
        assertEquals(PixelSize(640, 480), plans.first().analysis)
        assertEquals(true to null, plans[1].stillIsYuv to plans[1].analysis)
    }

    @Test
    fun `pictures for merging have at most 16 megapixels`() {
        val lens = testLens(
            yuvSizes = listOf(PixelSize(4000, 3000), PixelSize(1280, 720), PixelSize(640, 480)),
            slowYuvSizes = listOf(PixelSize(8000, 6000)),
        )
        for (plan in mergingPlans(lens).filter { it.stillIsYuv }) assertEquals(PixelSize(4000, 3000), plan.still)
        val huge = testLens(yuvSizes = listOf(PixelSize(8000, 6000)))
        assertEquals(false, huge.canMerge)
        assertEquals(true, lens.canMerge)
        assertEquals(false, lens.copy(manualSensor = false).canMerge)
        // Without anything to merge, an ordinary session is planned.
        assertEquals(false, mergingPlans(huge).first().stillIsYuv)
    }

    @Test
    fun `photos of a turn are the largest that fit into memory`() {
        fun turnSize(vararg sizes: PixelSize) = testLens(yuvSizes = sizes.toList()).turnSize
        assertEquals(PixelSize(4000, 3000), turnSize(PixelSize(640, 480), PixelSize(4000, 3000), PixelSize(1280, 720)))
        assertEquals(PixelSize(1280, 720), turnSize(PixelSize(640, 480), PixelSize(1280, 720), PixelSize(8000, 6000)))
        assertEquals(null, turnSize(PixelSize(640, 480), PixelSize(8000, 6000)))
        assertEquals(null, turnSize())
        val slow = testLens(yuvSizes = listOf(PixelSize(1280, 720)), slowYuvSizes = listOf(PixelSize(4000, 3000)))
        assertEquals(PixelSize(4000, 3000), slow.turnSize)
        // Merging still needs more.
        assertEquals(null, testLens(yuvSizes = listOf(PixelSize(1280, 720))).mergeSize)
    }

    @Test
    fun `a turn needs a back lens with an exposure that can be fixed`() {
        val lens = testLens()
        assertEquals(true, lens.canTurn)
        assertEquals(true, lens.copy(canLockExposure = false).canTurn)
        assertEquals(true, lens.copy(manualSensor = false).canTurn)
        assertEquals(false, lens.copy(manualSensor = false, canLockExposure = false).canTurn)
        assertEquals("Colours would change", false, lens.copy(canLockWhiteBalance = false).canTurn)
        assertEquals(false, lens.copy(yuvSizes = listOf(PixelSize(640, 480))).canTurn)
        assertEquals(false, lens.copy(facing = Facing.FRONT).canTurn)
        assertEquals(false, lens.copy(facing = Facing.EXTERNAL).canTurn)
    }

    @Test
    fun `the focal length in pixels follows the width of the picture`() {
        // 5 mm in front of a sensor that is 8 mm wide.
        val lens = testLens(focalLengthMm = 5f)
        assertEquals(2_500f, lens.focalPixels(PixelSize(4000, 3000)), 0.01f)
        assertEquals(2_500f, lens.focalPixels(PixelSize(4000, 2250)), 0.01f)
        assertEquals(800f, lens.focalPixels(PixelSize(1280, 720)), 0.01f)
        assertEquals("Upright", 2_500f, lens.focalPixels(PixelSize(3000, 4000)), 0.01f)
    }

    @Test
    fun `the focal length in pixels is right for pictures cut at the sides`() {
        // 4000 x 2250 pixels cover this sensor, so 3000 x 2250 have the same scale.
        val wide = testLens(focalLengthMm = 5f).copy(sensorWidthMm = 8f, sensorHeightMm = 4.5f)
        assertEquals(2_500f, wide.focalPixels(PixelSize(4000, 2250)), 0.01f)
        assertEquals(2_500f, wide.focalPixels(PixelSize(3000, 2250)), 0.01f)
        assertEquals(2_500f, wide.focalPixels(PixelSize(2250, 2250)), 0.01f)
        assertEquals("Upright", 2_500f, wide.focalPixels(PixelSize(2250, 3000)), 0.01f)
        assertEquals("Square from 4:3", 2_500f, testLens().focalPixels(PixelSize(3000, 3000)), 0.01f)
    }

    @Test
    fun `only a part of the sensor may be used for photos`() {
        assertEquals(6f, usedMm(8f, used = 3000, total = 4000), 0.001f)
        assertEquals(8f, usedMm(8f, used = 4000, total = 4000), 0.001f)
        // Without usable numbers, the whole sensor is the best guess.
        for ((used, total) in listOf(0 to 4000, 4000 to 0, 5000 to 4000)) assertEquals(8f, usedMm(8f, used, total), 0.001f)
    }

    @Test
    fun `a turn needs a known angle of view`() {
        val lens = testLens()
        assertEquals(false, lens.copy(focalLengthMm = 0f).canTurn)
        assertEquals(false, lens.copy(sensorWidthMm = 0f).canTurn)
        assertEquals(false, lens.copy(sensorHeightMm = 0f).canTurn)
    }

    @Test
    fun `a turn needs uncompressed photos, whatever the format`() {
        for (format in StillFormat.entries) {
            val plans = plans(testLens(), CaptureMode.PANORAMA, format, raw = RawChoice.WITH_PHOTO)
            assertEquals(StreamPlan(PixelSize(1440, 1080), PixelSize(4000, 3000), true, null, null, null), plans.first())
            // The engine tells that these photos cannot be joined.
            assertEquals(listOf(true, true, false), plans.map { it.stillIsYuv })
        }
    }

    @Test
    fun `a turn gives up live frames first`() {
        val plans = plans(testLens(), CaptureMode.PANORAMA, StillFormat.JPEG, liveFrames = true)
        assertEquals(PixelSize(640, 480) to true, plans.first().analysis to plans.first().stillIsYuv)
        assertEquals(plans.first().copy(analysis = null), plans[1])
        assertEquals(plans(testLens(), CaptureMode.PANORAMA, StillFormat.JPEG), plans.drop(1))
    }

    @Test
    fun `a turn also works with small photos`() {
        val lens = testLens(yuvSizes = listOf(PixelSize(1280, 720), PixelSize(640, 480)))
        val plan = plans(lens, CaptureMode.PANORAMA, StillFormat.JPEG).first()
        assertEquals(StreamPlan(PixelSize(1920, 1080), PixelSize(1280, 720), true, null, null, null), plan)
    }

    @Test
    fun `live frames are small and have the shape of the preview`() {
        val lens = testLens(
            yuvSizes = listOf(PixelSize(4000, 3000), PixelSize(800, 600), PixelSize(640, 360), PixelSize(320, 240)),
        )
        val plan = plans(lens, CaptureMode.PHOTO, StillFormat.JPEG, liveFrames = true).first()
        assertEquals(PixelSize(320, 240), plan.analysis)
        val wide = testLens(yuvSizes = listOf(PixelSize(640, 360)))
        assertEquals(null, plans(wide, CaptureMode.PHOTO, StillFormat.JPEG, liveFrames = true).first().analysis)
    }

    @Test
    fun `jpeg photo uses the largest jpeg size and a preview of the same shape`() {
        assertEquals(
            StreamPlan(PixelSize(1440, 1080), PixelSize(4000, 3000), stillIsYuv = false, raw = null, analysis = null, video = null),
            plan(testLens(), CaptureMode.PHOTO, StillFormat.JPEG, null),
        )
    }

    @Test
    fun `other photo formats use the largest yuv size`() {
        val lens = testLens(yuvSizes = listOf(PixelSize(640, 480), PixelSize(3200, 2400)))
        for (format in StillFormat.entries - StillFormat.JPEG) {
            val plan = plan(lens, CaptureMode.PHOTO, format, null)
            assertEquals(format.name, PixelSize(3200, 2400) to true, plan.still to plan.stillIsYuv)
        }
    }

    @Test
    fun `other photo formats fall back to jpeg without yuv`() {
        val plan = plan(testLens(yuvSizes = emptyList()), CaptureMode.PHOTO, StillFormat.HEIC, null)
        assertEquals(PixelSize(4000, 3000) to false, plan.still to plan.stillIsYuv)
    }

    @Test
    fun `reduced preview is at most 1280x720`() {
        val plan = plan(testLens(), CaptureMode.PHOTO, StillFormat.JPEG, null, reduced = true)
        assertEquals(PixelSize(960, 720), plan.preview)
    }

    @Test
    fun `photos use sizes that are too slow for bursts`() {
        val slow = listOf(PixelSize(4096, 3072))
        val lens = testLens(slowJpegSizes = slow, slowYuvSizes = slow)
        for (format in StillFormat.entries) {
            assertEquals(format.name, slow.single(), plan(lens, CaptureMode.PHOTO, format, null).still)
        }
    }

    @Test
    fun `reduced photo avoids the slow sizes`() {
        val lens = testLens(slowJpegSizes = listOf(PixelSize(4096, 3072)))
        val plan = plan(lens, CaptureMode.PHOTO, StillFormat.JPEG, null, reduced = true)
        assertEquals(PixelSize(4000, 3000), plan.still)
    }

    @Test
    fun `preview uses the closest shape when none match`() {
        val lens = testLens(previewSizes = listOf(PixelSize(1920, 1080), PixelSize(1080, 1080)))
        assertEquals(
            PixelSize(1080, 1080),
            plan(lens, CaptureMode.PHOTO, StillFormat.JPEG, null).preview,
        )
    }

    @Test
    fun `scan analyses frames of at most 1280x720 and takes no stills`() {
        assertEquals(
            StreamPlan(PixelSize(1920, 1080), null, stillIsYuv = false, raw = null, analysis = PixelSize(1280, 720), video = null),
            plan(testLens(), CaptureMode.SCAN, StillFormat.JPEG, null),
        )
    }

    @Test
    fun `video uses the profile size and takes no stills`() {
        assertEquals(
            StreamPlan(PixelSize(1920, 1080), null, stillIsYuv = false, raw = null, analysis = null, video = PixelSize(3840, 2160)),
            plan(testLens(), CaptureMode.VIDEO, StillFormat.JPEG, video),
        )
    }

    @Test
    fun `video without a profile is refused`() {
        assertThrows(IllegalArgumentException::class.java) {
            plan(testLens(), CaptureMode.VIDEO, StillFormat.JPEG, null)
        }
    }
}
