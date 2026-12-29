// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.core.camera

import io.github.loupgarou911xd.camera.core.settings.PixelSize
import org.junit.Assert.assertEquals
import org.junit.Test

class QuirksTest {
    private val affected = DeviceInfo("Acme", "One", sdk = 34)
    private val badSize = PixelSize(1280, 720)
    private val registry = QuirkRegistry(
        listOf(QuirkEntry("Green frames at 720p", { it.model == "One" }, Quirk.ExcludeSize(badSize))),
    )

    @Test
    fun `excluded size is removed from every list on affected devices`() {
        val sizes = listOf(badSize, PixelSize(640, 480))
        val lens = registry.apply(affected, testLens(jpegSizes = sizes, yuvSizes = sizes, previewSizes = sizes))

        val kept = listOf(PixelSize(640, 480))
        assertEquals(listOf(kept, kept, kept), listOf(lens.jpegSizes, lens.yuvSizes, lens.previewSizes))
    }

    @Test
    fun `other devices are unchanged`() {
        val other = affected.copy(model = "Two")
        assertEquals(testLens(), registry.apply(other, testLens()))
        assertEquals(emptyList<Quirk>(), registry.activeFor(other))
    }

    @Test
    fun `no quirks ship yet`() {
        assertEquals(emptyList<Quirk>(), QuirkRegistry.Default.activeFor(affected))
    }
}
