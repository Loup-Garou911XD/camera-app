// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.core.camera

import org.junit.Assert.assertEquals
import org.junit.Test

class LensCatalogTest {
    private fun choices(vararg lenses: LensCapabilities) =
        LensCatalog.choices(lenses.toList(), Facing.BACK).map { Triple(it.lens.id.cameraId, it.label, it.zoom) }

    @Test
    fun `single lens gives one 1x choice`() {
        assertEquals(listOf(Triple("0", "1x", 1f)), choices(testLens()))
    }

    @Test
    fun `logical camera with range 0,6 to 10 gives both choices on the same lens`() {
        assertEquals(
            listOf(Triple("0", "0.6x", 0.6f), Triple("0", "1x", 1f)),
            choices(testLens(isLogical = true, zoomMin = 0.6f)),
        )
    }

    @Test
    fun `separate ultrawide starts at its own 1x`() {
        assertEquals(
            listOf(Triple("2", "0.6x", 1f), Triple("0", "1x", 1f)),
            choices(testLens(), testLens(id = "2", focalLengthMm = 3f)),
        )
    }

    @Test
    fun `separate telephoto is shown when the main camera only zooms digitally`() {
        assertEquals(
            listOf(Triple("0", "1x", 1f), Triple("3", "3x", 1f)),
            choices(testLens(), testLens(id = "3", focalLengthMm = 15f)),
        )
    }

    @Test
    fun `separate lens inside the logical camera's range is hidden`() {
        assertEquals(
            listOf(Triple("0", "0.6x", 0.6f), Triple("0", "1x", 1f)),
            choices(testLens(isLogical = true, zoomMin = 0.6f), testLens(id = "3", focalLengthMm = 15f)),
        )
    }

    @Test
    fun `lens within 0,1 of an existing choice is hidden`() {
        assertEquals(
            listOf(Triple("2", "0.6x", 1f), Triple("0", "1x", 1f)),
            choices(
                testLens(),
                testLens(id = "2", focalLengthMm = 3f),
                testLens(id = "3", focalLengthMm = 3.3f),
            ),
        )
    }

    @Test
    fun `only lenses with the requested facing are used`() {
        assertEquals(emptyList<Any>(), choices(testLens(facing = Facing.FRONT)))
    }
}
