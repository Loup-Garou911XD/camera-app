// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.feature.capture

import io.github.loupgarou911xd.camera.core.camera.CameraReadings
import io.github.loupgarou911xd.camera.core.camera.ManualExposure
import io.github.loupgarou911xd.camera.core.camera.testLens
import io.github.loupgarou911xd.camera.core.imaging.Attitude
import kotlin.math.abs
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TurnGuideTest {
    private val second = 1_000_000_000L
    private val step = second / 50
    private val lens = testLens().copy(isoMin = 100, isoMax = 3_200, shutterMinNs = second / 8_000, shutterMaxNs = second)

    /** One call of the guide: when, how far the phone had turned without shake, and the answer. */
    private data class Seen(val time: Double, val turn: Float, val advice: Advice)

    /** A phone that is turned in front of the guide. It starts close to where the yaw jumps. */
    private inner class Phone(
        view: Float = 50f,
        limit: Float = 15f,
        private val startYaw: Float = 165f,
        var pitch: Float = 0f,
        var roll: Float = 0f,
        private val shake: Float = 0f,
    ) {
        private val guide = TurnGuide(view, limit)
        private var now = 5 * second
        var turn = 0f
            private set
        val seen = mutableListOf<Seen>()

        val time get() = (now - 5 * second) / 1e9
        val last get() = seen.last().advice
        val photos get() = seen.filter { it.advice.takesPhoto }
        val ended get() = seen.firstOrNull { it.advice.end != null }

        init {
            look()
        }

        private fun look() {
            val t = time
            // A hand that trembles around two speeds.
            val wobble = shake * (0.7f * sin(t * 44).toFloat() + 0.3f * sin(t * 17).toFloat())
            val attitude = Attitude.of(startYaw + turn + wobble, pitch + wobble, roll + wobble)
            seen += Seen(t, turn, guide.on(attitude, now))
        }

        /** Turns by [degrees], positive to the right, at [speed] degrees per second. */
        fun turn(degrees: Float, speed: Float = 10f) {
            val calls = Math.round(abs(degrees) / speed * 50)
            val from = turn
            for (i in 1..calls) {
                now += step
                turn = from + degrees * i / calls
                look()
            }
        }

        fun hold(seconds: Double) {
            repeat(Math.round(seconds * 50).toInt()) {
                now += step
                look()
            }
        }

        /** One call after [seconds] of silence, during which the phone turned by [degrees]. */
        fun gap(seconds: Double, degrees: Float) {
            now += (seconds * second).toLong()
            turn += degrees
            look()
        }

        /** When [hint] was first shown after [from], and when it was gone again. */
        fun shown(hint: Hint, from: Double = 0.0): Pair<Double, Double?> {
            val start = seen.indexOfFirst { it.time >= from && it.advice.hint == hint }
            assertTrue("$hint was never shown", start >= 0)
            return seen[start].time to seen.drop(start).firstOrNull { it.advice.hint != hint }?.time
        }

        fun never(hint: Hint) = assertTrue("$hint was shown", seen.none { it.advice.hint == hint })
    }

    @Test
    fun `the first photo is taken at once`() {
        val phone = Phone()
        assertEquals(Advice(true, Hint.TURN, 50f, null, null), phone.last)
    }

    @Test
    fun `a photo for each third of the view until 180 degrees are covered`() {
        for (sign in listOf(1f, -1f)) for (shake in listOf(0f, 0.3f)) {
            val phone = Phone(shake = shake)
            phone.turn(150f * sign)
            val name = "sign $sign, shake $shake"
            val end = phone.ended!!
            assertEquals(name, End.COMPLETE, end.advice.end)
            assertEquals(name, if (sign > 0) Direction.RIGHT else Direction.LEFT, end.advice.direction)
            assertEquals(name, 180f, end.advice.covered, 0f)
            assertEquals("$name: ended at", 130f, abs(end.turn), 0.5f)
            assertTrue("$name: the last photo", end.advice.takesPhoto)
            val photos = phone.photos
            assertTrue("$name: ${photos.size} photos", photos.size in 9..13)
            val turns = photos.map { abs(it.turn) }
            turns.zipWithNext().dropLast(1).forEach { (a, b) -> assertEquals("$name: $turns", 50f / 3, b - a, 0.9f) }
            assertTrue("$name: $turns", turns.last() - turns[turns.size - 2] in 1f..50f / 3 + 0.9f)
            phone.seen.zipWithNext().forEach { (a, b) -> assertTrue(b.advice.covered >= a.advice.covered) }
        }
    }

    @Test
    fun `covered grows with the turn`() {
        val phone = Phone()
        phone.turn(40f)
        assertEquals(90f, phone.last.covered, 0.1f)
        phone.turn(-10f)
        assertEquals("Turning back covers nothing less", 90f, phone.last.covered, 0.1f)
    }

    @Test
    fun `no direction below 3 degrees`() {
        val phone = Phone(shake = 0.2f)
        repeat(5) {
            phone.turn(2.4f, speed = 5f)
            phone.turn(-4.8f, speed = 5f)
            phone.turn(2.4f, speed = 5f)
        }
        assertEquals(1, phone.photos.size)
        assertTrue(phone.seen.all { it.advice.direction == null && it.advice.hint == Hint.TURN && it.advice.end == null })
        assertEquals(50f, phone.last.covered, 0f)
    }

    @Test
    fun `the direction is known from 3 degrees on`() {
        for (sign in listOf(1f, -1f)) {
            val phone = Phone()
            phone.turn(5f * sign)
            val known = phone.seen.first { it.advice.direction != null }
            assertEquals(3f, abs(known.turn), 0.25f)
            assertEquals(if (sign > 0) Direction.RIGHT else Direction.LEFT, known.advice.direction)
            phone.hold(1.0)
            assertNull(phone.last.hint)
        }
    }

    @Test
    fun `turning back by more than a third of the view ends it`() {
        for (sign in listOf(1f, -1f)) {
            val phone = Phone(shake = 0.2f)
            phone.turn(40f * sign)
            phone.turn(-15f * sign)
            phone.turn(20f * sign)
            assertNull(phone.ended)
            val photos = phone.photos.size
            val furthest = 45f
            phone.turn(-25f * sign)
            val end = phone.ended!!
            assertEquals(End.TURNED_BACK, end.advice.end)
            assertEquals(furthest - 50f / 3, abs(end.turn), 0.8f)
            assertEquals(photos, phone.photos.size)
        }
    }

    @Test
    fun `10 seconds of standing still end it`() {
        val atStart = Phone(shake = 0.3f)
        atStart.hold(12.0)
        assertEquals(End.STOOD_STILL, atStart.ended!!.advice.end)
        assertEquals(10.0, atStart.ended!!.time, 0.05)
        assertNull(atStart.ended!!.advice.direction)

        val halfway = Phone(shake = 0.2f)
        halfway.turn(-30f)
        val stopped = halfway.time
        halfway.hold(12.0)
        assertEquals(End.STOOD_STILL, halfway.ended!!.advice.end)
        assertEquals(stopped + 10, halfway.ended!!.time, 0.2)
        assertEquals(2, halfway.photos.size)
    }

    @Test
    fun `a very slow turn is not standing still`() {
        val phone = Phone()
        phone.turn(6f, speed = 0.15f)
        assertNull(phone.ended)
        // A silence without movement counts as well.
        phone.gap(10.0, 0f)
        assertEquals(End.STOOD_STILL, phone.last.end)
    }

    @Test
    fun `a jump that leaves less than a quarter shared ends it`() {
        for (sign in listOf(1f, -1f)) {
            val fits = Phone(view = 40f)
            fits.turn(14f * sign)
            fits.gap(1.0, 29f * sign)
            assertNull(fits.last.end)
            assertTrue(fits.last.takesPhoto)

            val phone = Phone(view = 40f)
            phone.turn(14f * sign)
            val lastPhoto = abs(phone.photos.last().turn)
            phone.gap(1.0, 31f * sign)
            assertEquals(End.TOO_FAST, phone.last.end)
            assertTrue(!phone.last.takesPhoto)
            assertEquals("Only what was taken", 40f + lastPhoto, phone.last.covered, 0.1f)
        }
    }

    @Test
    fun `gaps in the motion data change nothing`() {
        val phone = Phone()
        repeat(20) {
            phone.turn(4f)
            phone.gap(0.3, 3f)
        }
        assertEquals(End.COMPLETE, phone.ended!!.advice.end)
        assertTrue(phone.photos.size in 8..13)
        phone.never(Hint.SLOWER)
    }

    @Test
    fun `after the end nothing changes`() {
        val phone = Phone()
        phone.turn(140f)
        val end = phone.ended!!.advice
        val calls = phone.seen.size
        phone.turn(-60f)
        phone.gap(20.0, 100f)
        assertTrue(phone.seen.drop(calls).all { it.advice == end.copy(takesPhoto = false) })
        assertNull(end.hint)
    }

    @Test
    fun `slower above the limit until 80 percent of it`() {
        val phone = Phone(view = 100f)
        phone.turn(20f, speed = 14f)
        phone.never(Hint.SLOWER)
        val faster = phone.time
        phone.turn(20f, speed = 20f)
        val (shown, _) = phone.shown(Hint.SLOWER)
        assertEquals("Smoothed over a quarter of a second", faster + 0.45 * 0.25, shown, 0.1)
        phone.turn(26f, speed = 13f)
        assertNull("Above 80 percent", phone.shown(Hint.SLOWER).second)
        val slower = phone.time
        phone.turn(20f, speed = 10f)
        val gone = phone.shown(Hint.SLOWER).second
        assertNotNull(gone)
        assertEquals(slower + 0.1, gone!!, 0.15)
    }

    @Test
    fun `shaking hands do not make slower flicker`() {
        val calm = Phone(view = 100f, shake = 0.3f)
        calm.turn(50f, speed = 11f)
        calm.never(Hint.SLOWER)

        val fast = Phone(view = 100f, shake = 0.3f)
        fast.turn(60f, speed = 19f)
        val (shown, gone) = fast.shown(Hint.SLOWER)
        assertTrue(shown < 0.5)
        assertNull(gone)
    }

    @Test
    fun `higher and lower beyond 3 degrees until below 2`() {
        for ((sign, hint) in listOf(-1f to Hint.HIGHER, 1f to Hint.LOWER)) {
            val phone = Phone(pitch = 12f)
            phone.turn(20f)
            phone.pitch = 12f + 2.9f * sign
            phone.hold(1.0)
            phone.never(hint)
            phone.pitch = 12f + 3.1f * sign
            val off = phone.time
            phone.hold(1.5)
            assertEquals(off, phone.shown(hint).first, 0.03)
            phone.pitch = 12f + 2.1f * sign
            phone.hold(0.5)
            assertNull(phone.shown(hint).second)
            phone.pitch = 12f + 1.9f * sign
            val back = phone.time
            phone.hold(0.5)
            assertEquals(back, phone.shown(hint).second!!, 0.03)
        }
    }

    @Test
    fun `level beyond 5 degrees of roll, upright and sideways`() {
        for ((first, quarter) in listOf(2f to 0f, -87f to -90f, 93f to 90f, 178f to 180f)) {
            for (sign in listOf(1f, -1f)) {
                val phone = Phone(roll = first)
                phone.turn(20f)
                phone.roll = quarter + 4.8f * sign
                phone.hold(1.0)
                phone.never(Hint.LEVEL)
                phone.roll = quarter + 5.2f * sign
                val tipped = phone.time
                phone.hold(1.5)
                assertEquals("$first", tipped, phone.shown(Hint.LEVEL).first, 0.03)
                phone.roll = quarter
                phone.hold(0.1)
                assertNull("$first", phone.last.hint)
            }
        }
    }

    @Test
    fun `a hint stays for a second`() {
        val phone = Phone()
        phone.turn(20f)
        phone.pitch = -4f
        phone.hold(0.1)
        phone.pitch = 0f
        phone.hold(2.0)
        val (shown, gone) = phone.shown(Hint.HIGHER)
        assertEquals(shown + 1, gone!!, 0.03)

        val start = Phone()
        start.turn(10f, speed = 14f)
        start.hold(1.0)
        assertEquals("The first hint too", 1.0, start.shown(Hint.TURN).second!!, 0.03)
    }

    @Test
    fun `slower wins over the other hints at once`() {
        val phone = Phone(view = 100f)
        phone.turn(20f)
        phone.pitch = -6f
        phone.roll = 8f
        phone.hold(0.1)
        assertEquals("Higher before level", Hint.HIGHER, phone.last.hint)
        val faster = phone.time
        phone.turn(20f, speed = 30f)
        assertTrue(phone.shown(Hint.SLOWER).first - faster < 0.3)
        assertEquals(Hint.SLOWER, phone.last.hint)
        phone.turn(30f)
        assertEquals("Then the next one", Hint.HIGHER, phone.last.hint)
        phone.pitch = 0f
        phone.hold(1.5)
        assertEquals(Hint.LEVEL, phone.last.hint)
    }

    private fun exposure(iso: Int?, shutterNs: Long?) =
        TurnPlanner.exposure(CameraReadings(iso, shutterNs, focusDioptres = 1f), lens)

    @Test
    fun `the shutter is shortened to a 200th of a second`() {
        assertEquals(ManualExposure(400, second / 200), exposure(100, second / 50))
        assertEquals(ManualExposure(200, second / 200), exposure(100, second / 100))
    }

    @Test
    fun `iso is raised by 4 times at most and never above the limit`() {
        assertEquals(ManualExposure(400, second / 40), exposure(100, second / 10))
        assertEquals(ManualExposure(3_200, second / 100), exposure(1_600, second / 50))
        assertEquals(ManualExposure(3_200, second / 50), exposure(3_200, second / 50))
        assertEquals("Boosted by the camera", ManualExposure(3_200, second / 15), exposure(6_400, second / 15))
    }

    @Test
    fun `a short shutter stays`() {
        assertEquals(ManualExposure(100, second / 200), exposure(100, second / 200))
        assertEquals(ManualExposure(125, second / 1_000), exposure(125, second / 1_000))
    }

    @Test
    fun `without values there is no exposure`() {
        assertNull(exposure(null, second / 50))
        assertNull(exposure(100, null))
        val fixed = lens.copy(manualSensor = false, isoMin = 0, isoMax = 0)
        assertNull(TurnPlanner.exposure(CameraReadings(100, second / 50, null), fixed))
    }

    @Test
    fun `the fastest turn blurs by 3 pixels`() {
        assertEquals(15f, TurnPlanner.fastest(second / 200, 40f), 0.001f)
        assertEquals(3.75f, TurnPlanner.fastest(second / 50, 40f), 0.001f)
    }
}
