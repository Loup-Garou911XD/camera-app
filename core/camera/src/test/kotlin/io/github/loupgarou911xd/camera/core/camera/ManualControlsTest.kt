// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.core.camera

import kotlin.math.log2
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ManualControlsTest {
    private val back = testLens().copy(
        isoMin = 100, isoMax = 6400, shutterMinNs = 100_000, shutterMaxNs = 32_000_000_000,
        closestFocusDioptres = 10f, awbModes = listOf(1, 2, 5), canSetTemperature = true,
    )
    private val front = back.copy(
        isoMax = 1600, shutterMaxNs = 200_000_000, closestFocusDioptres = 0f, awbModes = listOf(1), canSetTemperature = false,
    )

    @Test
    fun `values are limited to what the lens offers`() {
        val wanted = ManualControls(ManualExposure(6400, 30_000_000_000), focusDioptres = 4f, WhiteBalance.Preset(5))
        assertEquals(wanted, wanted.limitedTo(back))
        assertEquals(
            ManualControls(ManualExposure(1600, 200_000_000), focusDioptres = null, WhiteBalance.Auto),
            wanted.limitedTo(front),
        )
        assertEquals(10f, ManualControls(focusDioptres = 25f).limitedTo(back).focusDioptres)
    }

    @Test
    fun `an unsupported temperature becomes automatic`() {
        val warm = ManualControls(whiteBalance = WhiteBalance.Temperature(3_000))
        assertEquals(warm, warm.limitedTo(back))
        assertEquals(WhiteBalance.Auto, warm.limitedTo(front).whiteBalance)
        val extreme = ManualControls(whiteBalance = WhiteBalance.Temperature(50_000)).limitedTo(back)
        assertEquals(WhiteBalance.Temperature(10_000), extreme.whiteBalance)
    }

    @Test
    fun `without manual control everything is automatic`() {
        val wanted = ManualControls(ManualExposure(200, 1_000_000), 2f, WhiteBalance.Locked)
        assertEquals(ManualControls(), wanted.limitedTo(back.copy(manualSensor = false)))
    }

    @Test
    fun `the lock is kept where the lens can lock`() {
        val locked = ManualControls(lock = true)
        assertEquals(locked, locked.limitedTo(back))
        assertEquals(
            "White balance is still held",
            ManualControls(whiteBalance = WhiteBalance.Locked),
            locked.limitedTo(back.copy(canLockExposure = false)),
        )
        val neither = back.copy(canLockExposure = false, canLockWhiteBalance = false)
        assertEquals(ManualControls(), locked.limitedTo(neither))
        val simple = back.copy(manualSensor = false)
        val wanted = ManualControls(ManualExposure(200, 1_000_000), 2f, WhiteBalance.Preset(5), lock = true)
        assertEquals(wanted, wanted.limitedTo(back))
        assertEquals("Only the lock is left", locked, wanted.limitedTo(simple))
        assertEquals(ManualControls(), wanted.limitedTo(simple.copy(canLockExposure = false)))
        assertEquals(ManualControls(), ManualControls().limitedTo(simple))
    }

    @Test
    fun `the lock holds white balance unless something else sets it`() {
        assertTrue(ManualControls(lock = true).holdsWhiteBalance)
        assertTrue(ManualControls(whiteBalance = WhiteBalance.Locked).holdsWhiteBalance)
        assertFalse(ManualControls().holdsWhiteBalance)
        assertFalse(ManualControls(whiteBalance = WhiteBalance.Preset(5), lock = true).holdsWhiteBalance)
    }

    @Test
    fun `the preview stays quick and makes up for it with ISO`() {
        assertEquals(ManualExposure(100, 20_000_000), previewExposure(ManualExposure(100, 20_000_000), back))
        assertEquals(ManualExposure(1_000, 100_000_000), previewExposure(ManualExposure(100, 1_000_000_000), back))
        assertEquals(ManualExposure(6_400, 100_000_000), previewExposure(ManualExposure(400, 30_000_000_000), back))
    }

    @Test
    fun `steps cover the whole range without repeating`() {
        for (lens in listOf(back, front, back.copy(shutterMinNs = 13_611, shutterMaxNs = 10_319_000_832, isoMax = 1_000))) {
            val shutter = ExposureSteps.shutter(lens)
            assertEquals(lens.shutterMinNs, shutter.first())
            assertEquals(lens.shutterMaxNs, shutter.last())
            assertEvenSteps(shutter.map { it.toDouble() })
            val iso = ExposureSteps.iso(lens)
            assertEquals(lens.isoMin, iso.first())
            assertEquals(lens.isoMax, iso.last())
            assertEvenSteps(iso.map { it.toDouble() })
        }
        assertTrue(ExposureSteps.shutter(back).containsAll(listOf(8_000_000L, 1_000_000_000L, 2_000_000_000L)))
        assertTrue(ExposureSteps.iso(back).containsAll(listOf(125, 160, 200, 3_200)))
    }

    private fun assertEvenSteps(values: List<Double>) = values.zipWithNext { a, b ->
        assertTrue("$a then $b", b > a && log2(b / a) <= 0.36)
    }

    @Test
    fun `amplification after the sensor counts as ISO`() {
        assertEquals(800, effectiveIso(400, 200))
        assertEquals(400, effectiveIso(400, 100))
        assertEquals(400, effectiveIso(400, null))
        assertEquals(null, effectiveIso(null, 200))
    }

    @Test
    fun `the lens has arrived when it rests at the wanted distance`() {
        // The preview was told to go there.
        assertTrue(hasLensArrived(wanted = 1.5f, asked = 1.5f, isAutomatic = false, reported = 1.2f, isMoving = false))
        assertFalse(hasLensArrived(wanted = 1.5f, asked = 1.5f, isAutomatic = false, reported = 1.5f, isMoving = true))
        // The preview still shows an older distance.
        assertFalse(hasLensArrived(wanted = 1.5f, asked = 3f, isAutomatic = false, reported = 1.5f, isMoving = false))
        // Automatic focus brought it there by itself.
        assertTrue(hasLensArrived(wanted = 1.5f, asked = 0f, isAutomatic = true, reported = 1.52f, isMoving = false))
        assertFalse(hasLensArrived(wanted = 1.5f, asked = 0f, isAutomatic = true, reported = 4f, isMoving = false))
        assertFalse(hasLensArrived(wanted = 1.5f, asked = 0f, isAutomatic = true, reported = 1.5f, isMoving = true))
        assertFalse(hasLensArrived(wanted = 1.5f, asked = null, isAutomatic = true, reported = null, isMoving = false))
    }
}
