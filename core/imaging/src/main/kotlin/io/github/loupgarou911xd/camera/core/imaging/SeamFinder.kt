// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.core.imaging

/** Finds where two pictures that overlap are best cut. */
object SeamFinder {
    /**
     * The way from the top row to the bottom row with the least [cost], which has one value for each place, row by row.
     * Returns one column for each row. Neighbouring rows are at most one column apart.
     */
    fun find(width: Int, height: Int, cost: FloatArray): IntArray {
        require(width > 0 && height > 0 && cost.size >= width * height)
        // The least cost of all ways that end in each column of the row above, and of this row.
        var above = FloatArray(width) { cost[it] }
        var here = FloatArray(width)
        // Where the best way came from: -1, 0 or 1 columns aside.
        val from = ByteArray(width * height)
        for (y in 1 until height) {
            val start = y * width
            for (x in 0 until width) {
                var best = above[x]
                var aside = 0
                if (x > 0 && above[x - 1] < best) {
                    best = above[x - 1]
                    aside = -1
                }
                if (x < width - 1 && above[x + 1] < best) {
                    best = above[x + 1]
                    aside = 1
                }
                here[x] = best + cost[start + x]
                from[start + x] = aside.toByte()
            }
            val done = above
            above = here
            here = done
        }
        val seam = IntArray(height)
        var x = 0
        for (i in 1 until width) if (above[i] < above[x]) x = i
        for (y in height - 1 downTo 0) {
            seam[y] = x
            x += from[y * width + x]
        }
        return seam
    }
}
