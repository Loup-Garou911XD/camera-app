// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.core.imaging

import java.util.Random
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.tan
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CylinderTest {
    private val turns = Turns()
    private val focal = turns.focalPixels.toFloat()

    private fun cylinder(pitch: Float = 0f, scale: Float = 1f) = Cylinder(focal * scale, (800 * scale).toInt() / 2 * 2, pitch)

    private fun Cylinder.project(attitude: Attitude) = runBlocking { project(turns.shot(attitude), focal, attitude) }

    // Written down again here, so that a mistake in the class shows.
    private fun Cylinder.column(yaw: Double) = Math.toRadians(yaw) * pixelsPerRadian

    private fun Cylinder.row(pitch: Double) =
        (height - 1) / 2.0 - (tan(Math.toRadians(pitch)) - tan(Math.toRadians(this.pitch.toDouble()))) * pixelsPerRadian

    private fun Piece.isKnown(x: Int, y: Int) = known[y * luma.width + x].toInt() != 0

    private fun Piece.level(x: Int, y: Int) = luma.data[y * luma.width + x].toInt() and 0xFF

    /** The middle of what [weight] marks, or null if it is missing or may go on outside of [places]. */
    private fun middle(places: IntRange, isKnown: (Int) -> Boolean, weight: (Int) -> Int): Double? {
        if (places.any { !isKnown(it) } || weight(places.first) > 0 || weight(places.last) > 0) return null
        val total = places.sumOf { max(0, weight(it)) }
        return if (total == 0) null else places.sumOf { it.toDouble() * max(0, weight(it)) } / total
    }

    @Test
    fun `the horizon is a straight line`() {
        for (pitch in listOf(0f, 10f, -10f)) for (roll in listOf(0f, 90f)) for (aim in listOf(0f, pitch)) {
            val cylinder = cylinder(aim)
            val piece = cylinder.project(Attitude.of(-20f, pitch, roll))
            val expected = cylinder.row(0.0)
            val near = expected.roundToInt() - 12..expected.roundToInt() + 12
            val rows = (0 until piece.luma.width).mapNotNull { x ->
                middle(near, { piece.isKnown(x, it) }) { piece.level(x, it) - 180 }
            }
            // The photo ends in a slant, so its outermost columns do not show the horizon.
            val whole = (0 until piece.luma.width).count { x -> near.all { piece.isKnown(x, it) } }
            assertEquals(whole, rows.size)
            assertTrue("Seen in $whole of ${piece.luma.width} columns", whole > piece.luma.width * 0.85)
            assertTrue("Pitch $pitch, roll $roll: ${rows.min()} to ${rows.max()}", rows.max() - rows.min() <= 1)
            assertEquals(expected, rows.average(), 0.3)
        }
    }

    @Test
    fun `upright lines stay upright`() {
        for (roll in listOf(0f, 5f, 90f, 270f)) for (pitch in listOf(0f, 10f)) {
            val cylinder = cylinder(pitch)
            val piece = cylinder.project(Attitude.of(-20f, pitch, roll))
            var seen = 0
            for (post in turns.posts) {
                val expected = cylinder.column(post) - piece.left
                val near = expected.roundToInt() - 12..expected.roundToInt() + 12
                if (near.first < 0 || near.last >= piece.luma.width) continue
                val columns = (0 until cylinder.height).filter { abs(it - cylinder.row(0.0)) > 12 }.mapNotNull { y ->
                    middle(near, { piece.isKnown(it, y) }) { 45 - piece.level(it, y) }
                }
                if (columns.size < 300) continue
                seen++
                assertTrue("Roll $roll, post $post: ${columns.min()} to ${columns.max()}", columns.max() - columns.min() <= 1)
                assertEquals(expected, columns.average(), 0.3)
            }
            assertTrue("Roll $roll shows $seen posts", seen >= 2)
        }
    }

    @Test
    fun `content lands where it belongs`() {
        val random = Random(1)
        for ((yaw, pitch, roll) in listOf(
            Triple(-20.3f, 0f, 0f), Triple(30f, 7f, 93f), Triple(-100f, -8f, 266f), Triple(178f, 4f, 184f), Triple(-178f, 4f, 45f),
        )) for (scale in listOf(1f, 0.77f)) {
            val cylinder = cylinder(pitch / 2, scale)
            val piece = cylinder.project(Attitude.of(yaw, pitch, roll))
            var places = 0
            while (places < 100) {
                val x = random.nextInt(piece.luma.width)
                val y = random.nextInt(cylinder.height)
                if (!piece.isKnown(x, y)) continue
                val atYaw = Math.toDegrees((piece.left + x) / cylinder.pixelsPerRadian.toDouble())
                val high = tan(Math.toRadians(cylinder.pitch.toDouble())) + ((cylinder.height - 1) / 2.0 - y) / cylinder.pixelsPerRadian
                val atPitch = Math.toDegrees(atan(high))
                // A lens and sampling soften hard edges, so these are left to the tests above.
                val isEdge = turns.posts.any { abs(turnBetween(it.toFloat(), atYaw.toFloat())) < 0.8 } || abs(atPitch) < 0.8
                if (isEdge) continue
                places++
                val place = "($atYaw, $atPitch) at yaw $yaw, roll $roll, scale $scale"
                assertEquals(place, turns.trueLuma(atYaw, atPitch), piece.level(x, y).toDouble(), 3.0)
                val i = y / 2 * (piece.luma.width / 2) + x / 2
                assertEquals(place, turns.trueU(atYaw, atPitch), (piece.u[i].toInt() and 0xFF).toDouble(), 3.0)
                assertEquals(place, turns.trueV(atYaw, atPitch), (piece.v[i].toInt() and 0xFF).toDouble(), 3.0)
            }
        }
    }

    @Test
    fun `a photo at its own scale keeps its rows and says where it ends`() {
        val cylinder = Cylinder(focal, turns.height + 20, 0f)
        val attitude = Attitude.of(0f, 0f, 0f)
        val shot = turns.shot(attitude)
        val piece = runBlocking { cylinder.project(shot, focal, attitude) }
        assertEquals(0, piece.left % 2)
        assertEquals(piece.luma.width * cylinder.height, piece.known.size)
        assertEquals(piece.luma.width / 2 * (cylinder.height / 2), piece.u.size)
        val middle = -piece.left
        for (y in 0 until cylinder.height) {
            assertEquals("Row $y", y in 10 until turns.height + 10, piece.isKnown(middle, y))
            if (!piece.isKnown(middle, y)) continue
            // The middle of an even width lies between two pixels.
            val row = (y - 10) * shot.yStride + turns.width / 2
            val both = ((shot.y[row - 1].toInt() and 0xFF) + (shot.y[row].toInt() and 0xFF)) / 2.0
            assertEquals(both, piece.level(middle, y).toDouble(), 0.6)
        }
        // From one edge of the photo to the other, to the last whole pixel.
        val reach = floor(atan((turns.width - 1) / 2.0 / focal) * focal).toInt()
        val row = cylinder.height / 2
        val known = (0 until piece.luma.width).filter { piece.isKnown(it, row) }.map { it + piece.left }
        assertEquals((-reach..reach).toList(), known)
    }

    @Test
    fun `180 degrees fit into 24 megapixels`() {
        for ((width, height) in listOf(4000 to 3000, 4608 to 3456, 1632 to 1224)) for (isUpright in listOf(true, false)) {
            for (pitch in listOf(0f, 10f, -10f)) {
                val own = (width / 2 / tan(Math.toRadians(33.0))).toFloat()
                val name = "$width by $height, upright $isUpright, pitch $pitch"
                val cylinder = Cylinder.sizeFor(own, width, height, isUpright, MOST, pitch)
                // Pieces start and end at an even column.
                val pixels = (floor(PI * cylinder.pixelsPerRadian).toLong() + 4) * cylinder.height
                assertTrue("$name: $pixels", pixels <= MOST)
                assertTrue(name, cylinder.pixelsPerRadian <= own)
                assertEquals(0, cylinder.height % 2)
                if (width == 1632) assertEquals(name, own, cylinder.pixelsPerRadian, 0f) else assertTrue("$name: $pixels", pixels > MOST * 0.99)
                // The middle of a photo fits exactly.
                val half = Math.toDegrees(atan((if (isUpright) width else height) / 2.0 / own))
                assertEquals(name, -0.5, cylinder.row(pitch + half), 1.5)
                assertEquals(name, cylinder.height - 0.5, cylinder.row(pitch - half), 1.5)
            }
        }
    }

    private companion object {
        const val MOST = 24_000_000
    }
}
