// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.core.media

import io.github.loupgarou911xd.camera.core.settings.PrivacyLevel
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FileNamerTest {
    @Test
    fun `a series shares one name and counts from one`() {
        assertEquals(listOf("a_1", "a_2"), listOf(1, 2).map { FileNamer.numbered("a", it) })
    }

    private val clock = Clock.fixed(Instant.parse("2026-12-29T20:05:09.007Z"), ZoneId.of("Asia/Kolkata"))

    @Test
    fun `standard names hold the local date and time`() {
        val namer = FileNamer(clock)
        assertEquals("IMG_20261230_013509_007", namer.name(PrivacyLevel.STANDARD, video = false))
        assertEquals("VID_20261230_013509_007", namer.name(PrivacyLevel.STANDARD, video = true))
    }

    @Test
    fun `private names are random and say nothing`() {
        val namer = FileNamer(clock)
        val first = namer.name(PrivacyLevel.PRIVATE, video = false)
        assertTrue(first, first.matches(Regex("[0-9a-f]{16}")))
        assertNotEquals(first, namer.name(PrivacyLevel.PRIVATE, video = false))
    }

    @Test
    fun `private names come from the given source`() {
        assertEquals("abc", FileNamer(clock) { "abc" }.name(PrivacyLevel.PRIVATE, video = true))
    }
}
