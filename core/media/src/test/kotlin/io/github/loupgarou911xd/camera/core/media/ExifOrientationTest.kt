// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.core.media

import org.junit.Assert.assertEquals
import org.junit.Test

class ExifOrientationTest {
    @Test
    fun `plain rotations`() {
        assertEquals(listOf(1, 6, 3, 8), listOf(0, 90, 180, 270).map { exifOrientation(it, mirrored = false) })
    }

    @Test
    fun `rotations that are then mirrored`() {
        assertEquals(listOf(2, 5, 4, 7), listOf(0, 90, 180, 270).map { exifOrientation(it, mirrored = true) })
    }
}
