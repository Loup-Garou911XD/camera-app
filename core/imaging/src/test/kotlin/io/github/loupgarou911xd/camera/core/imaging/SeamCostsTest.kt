// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.core.imaging

import java.util.Random
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SeamCostsTest {
    private val random = Random(3)

    private fun picture() = Array(3) { ByteArray(COLUMNS * ROWS).also { random.nextBytes(it) } }

    @Test
    fun `it does not matter into how many parts the rows are split`() {
        val costs = SeamCosts(picture(), picture(), COLUMNS, ROWS, Light(0.9f, 0.002f, -0.001f))
        fun costs(starts: List<Int>) = FloatArray((COLUMNS - 2 * ASIDE) * ROWS).also { into ->
            for ((from, to) in starts.zip(starts.drop(1) + ROWS)) costs.find(from until to, ASIDE, into)
        }
        val whole = costs(listOf(0))
        assertTrue(whole.all { it > 0 })
        // Two halves, parts smaller than the area that is summed up, and single rows.
        for (starts in listOf(listOf(0, ROWS / 2), listOf(0, 1, 3, 6, ROWS - 2), List(ROWS) { it })) {
            assertArrayEquals("Parts from $starts", whole, costs(starts), 0f)
        }
    }

    private companion object {
        const val COLUMNS = 40
        const val ROWS = 30
        const val ASIDE = 5
    }
}
