// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.feature.capture

import io.github.loupgarou911xd.camera.core.camera.CameraReadings
import io.github.loupgarou911xd.camera.core.camera.Lamps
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
        /** How long a photo takes to arrive, exposed halfway through. Null if the test lets it arrive itself. */
        private val latency: Double? = 0.0,
        /** Calls of the guide per second. */
        private val rate: Int = 50,
    ) {
        private val guide = TurnGuide(view, limit)
        private var now = 5 * second
        var turn = 0f
            private set
        val seen = mutableListOf<Seen>()

        private var askedAt: Double? = null
        private var shot: Attitude? = null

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
            askedAt?.let { asked ->
                val after = t - asked + 1e-6
                if (shot == null && after >= latency!! / 2) shot = attitude
                if (after >= latency!!) {
                    guide.took(shot!!)
                    askedAt = null
                    shot = null
                }
            }
            val advice = guide.on(attitude, now)
            seen += Seen(t, turn, advice)
            if (advice.takesPhoto && latency != null) {
                if (latency == 0.0) guide.took(attitude) else askedAt = t
            }
        }

        /** The photo that was asked for arrives, exposed when the phone had turned [at] degrees. */
        fun arrive(at: Float = turn) = guide.took(Attitude.of(startYaw + at, pitch, roll))

        /** A call of the guide whose time differs by [nanos] from the last one, after turning by [degrees]. */
        fun call(nanos: Long, degrees: Float) {
            now += nanos
            turn += degrees
            look()
        }

        /** Turns by [degrees], positive to the right, at [speed] degrees per second. */
        fun turn(degrees: Float, speed: Float = 10f) {
            val calls = Math.round(abs(degrees) / speed * rate)
            val from = turn
            for (i in 1..calls) {
                now += second / rate
                turn = from + degrees * i / calls
                look()
            }
        }

        fun hold(seconds: Double) {
            repeat(Math.round(seconds * rate).toInt()) {
                now += second / rate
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
        assertEquals(Advice(true, Hint.TURN, 0f, null, null), phone.last)
        phone.hold(0.1)
        assertEquals(50f, phone.last.covered, 0f)
    }

    @Test
    fun `a photo for each third of the view until the photos cover 180 degrees`() {
        for (sign in listOf(1f, -1f)) for (shake in listOf(0f, 0.3f)) for (latency in listOf(0.0, 0.2)) {
            val phone = Phone(shake = shake, latency = latency)
            phone.turn(150f * sign)
            val name = "sign $sign, shake $shake, latency $latency"
            val end = phone.ended!!
            assertEquals(name, End.COMPLETE, end.advice.end)
            assertEquals(name, if (sign > 0) Direction.RIGHT else Direction.LEFT, end.advice.direction)
            assertEquals(name, 180f, end.advice.covered, 0f)
            assertTrue("$name: no photo with the end", !end.advice.takesPhoto)
            val photos = phone.photos
            assertTrue("$name: ${photos.size} photos", photos.size in 9..13)
            val turns = photos.map { abs(it.turn) }
            // Covered degrees count from where the first photo was exposed.
            assertEquals("$name: the last photo", 130f + latency.toFloat() / 2 * 10, turns.last(), 0.9f)
            assertEquals("$name: ends when it has arrived", photos.last().time + maxOf(latency, 0.02), end.time, 0.011)
            // A photo counts from where it was exposed, a little after it was asked for.
            val third = 50f / 3 + latency.toFloat() / 2 * 10
            turns.zipWithNext().dropLast(1).forEach { (a, b) -> assertEquals("$name: $turns", third, b - a, 0.9f) }
            assertTrue("$name: $turns", turns.last() - turns[turns.size - 2] < third - 1)
            phone.seen.zipWithNext().forEach { (a, b) -> assertTrue(b.advice.covered >= a.advice.covered) }
            phone.never(Hint.SLOWER)
        }
    }

    @Test
    fun `covered counts the photos that were taken`() {
        val phone = Phone(latency = null)
        phone.turn(10f)
        assertEquals(0f, phone.last.covered, 0f)
        phone.arrive(at = 0f)
        phone.turn(10f)
        assertEquals("The second photo is not there yet", 50f, phone.last.covered, 0f)
        phone.arrive(at = 17f)
        phone.turn(-10f)
        assertEquals(67f, phone.last.covered, 0.01f)
    }

    @Test
    fun `no further photo is due until the last one has arrived`() {
        val phone = Phone(latency = null)
        phone.arrive()
        phone.turn(24f)
        assertEquals(2, phone.photos.size)
        // The next place counts from where the photo was really exposed.
        phone.arrive(at = 20f)
        phone.turn(12f)
        assertEquals(2, phone.photos.size)
        phone.turn(2f)
        assertEquals(3, phone.photos.size)
        assertEquals(20f + 50f / 3, phone.photos.last().turn, 0.25f)
        phone.never(Hint.SLOWER)
    }

    @Test
    fun `a photo held back by the last one is due at once and says slower`() {
        for (sign in listOf(1f, -1f)) {
            val phone = Phone(latency = null)
            phone.arrive()
            phone.turn(24.8f * sign)
            phone.never(Hint.SLOWER)
            // While it waits, and not only when the last one arrives.
            phone.turn(15.2f * sign)
            assertEquals("Half the view past the last photo", 2.5, phone.shown(Hint.SLOWER).first, 0.03)
            assertNull(phone.shown(Hint.SLOWER).second)
            phone.arrive(at = 18f * sign)
            phone.hold(0.02)
            assertTrue(phone.last.takesPhoto)
            assertEquals(Hint.SLOWER, phone.last.hint)
            assertNull(phone.ended)
        }
    }

    @Test
    fun `slower goes when the camera has caught up, and after a second at the earliest`() {
        for (waited in listOf(0.2, 3.0)) {
            val phone = Phone(latency = null)
            phone.arrive()
            phone.turn(26f)
            phone.turn(waited.toFloat() * 2, speed = 2f)
            phone.arrive(at = 18f)
            val caughtUp = phone.time
            phone.turn(3f, speed = 2f)
            val (shown, gone) = phone.shown(Hint.SLOWER)
            assertEquals("$waited", maxOf(caughtUp, shown + 1), gone!!, 0.03)
        }
    }

    @Test
    fun `who has stopped is not told to turn slower`() {
        for (shake in listOf(0f, 0.3f)) for (sign in listOf(1f, -1f)) {
            val phone = Phone(latency = null, shake = shake, roll = 8f)
            phone.arrive()
            phone.turn(26f * sign)
            val (shown, _) = phone.shown(Hint.SLOWER)
            phone.hold(6.0)
            assertEquals("It stays for a second", shown + 1, phone.shown(Hint.SLOWER).second!!, 0.1)
            assertTrue("Other hints get their turn", phone.seen.filter { it.time > shown + 1.5 }.all { it.advice.hint == Hint.LEVEL })
            // The next place was passed long ago, but there is still nothing to slow down.
            phone.arrive(at = 9f * sign)
            phone.hold(1.0)
            assertEquals(3, phone.photos.size)
            assertEquals(Hint.LEVEL, phone.last.hint)
            phone.turn(10f * sign)
            assertEquals("It goes on too soon", Hint.SLOWER, phone.last.hint)
        }
    }

    @Test
    fun `a photo held back during a gap in the motion data says slower`() {
        val phone = Phone(latency = null)
        phone.arrive()
        phone.turn(20f)
        phone.never(Hint.SLOWER)
        phone.arrive(at = 18f)
        phone.gap(0.5, 18f)
        assertTrue(phone.last.takesPhoto)
        assertEquals(Hint.SLOWER, phone.last.hint)
    }

    /**
     * A turn with a camera that has room for two photos. A photo is there [lag] seconds after there is room, and each
     * one is joined after the one before. Somebody who [obeys] turns at [then] of the speed from a second after
     * "Slower" appears until a second after it has gone.
     */
    private inner class SlowCamera(
        private val view: Float,
        speed: Float,
        private val lag: Double,
        private val secondJoin: Double,
        private val laterJoins: Double = 1.0,
        obeys: Boolean = true,
        then: Float = 1 / 3f,
    ) {
        private val phone = Phone(view = view, limit = 1_000f, latency = null)
        private val releases = mutableListOf<Double>()
        private var joinedAt = 0.0
        private var open = 0
        private var taken = 0
        private var startedAt: Double? = null
        private var shotAt: Float? = null

        /** When "Slower" appeared and went, unless the turn ended meanwhile. */
        val slower = mutableListOf<Pair<Double, Double>>()
        val firstSlower get() = phone.seen.firstOrNull { it.advice.hint == Hint.SLOWER }?.time
        val end get() = phone.ended!!.advice.end
        val endedAt get() = phone.ended!!.time

        init {
            var isDue = true
            var shownSince: Double? = null
            var isSlow = false
            while (phone.ended == null) {
                isDue = work(isDue)
                // It begins after a second.
                phone.call(step, (if (phone.time < 1) 0f else if (isSlow) speed * then else speed) / 50)
                isDue = isDue || phone.last.takesPhoto
                val now = phone.time
                val isShown = phone.last.hint == Hint.SLOWER
                if (isShown && shownSince == null) shownSince = now
                if (!isShown && shownSince != null && phone.ended == null) {
                    slower += shownSince to now
                    shownSince = null
                }
                if (obeys) {
                    if (shownSince != null && now - shownSince >= 1) isSlow = true
                    if (shownSince == null && (slower.isEmpty() || now - slower.last().second >= 1)) isSlow = false
                }
            }
        }

        /** Returns whether a photo still waits for room. */
        private fun work(isDue: Boolean): Boolean {
            val now = phone.time
            open -= releases.count { it <= now }
            releases.removeAll { it <= now }
            val starts = isDue && startedAt == null && open < 2
            if (starts) {
                startedAt = now
                open++
            }
            val started = startedAt ?: return isDue
            if (shotAt == null && now >= started + 0.77 * lag) shotAt = phone.turn
            if (now >= started + lag) {
                if (phone.arrive(at = shotAt!!)) joins(now)
                startedAt = null
                shotAt = null
            }
            return isDue && !starts
        }

        private fun joins(now: Double) {
            taken++
            joinedAt = maxOf(now, joinedAt) + when (taken) {
                1 -> 0.6
                2 -> secondJoin
                else -> laterJoins
            }
            // The first photo is kept until the second has been joined.
            if (taken == 2) releases += joinedAt
            if (taken >= 2) releases += joinedAt
        }
    }

    private val views = listOf(40f, 45f, 52f)

    /** From a quick phone to the emulator. */
    private val lags = listOf(0.3, 0.5, 0.93)

    @Test
    fun `slower comes in time to save a turn whose second photo is joined slowly`() {
        for (view in views) for (lag in lags) for (later in listOf(1.0, 2.0)) for (speed in listOf(5f, 6f, 7f, 7.5f)) {
            for (then in listOf(1 / 3f, 0f)) {
                val turn = SlowCamera(view, speed, lag, secondJoin = 3.5, laterJoins = later, then = then)
                assertEquals("view $view, lag $lag, later $later, speed $speed, then $then", End.COMPLETE, turn.end)
            }
        }
        val ignored = SlowCamera(40f, 7f, 0.93, secondJoin = 3.5, obeys = false)
        assertEquals("Without slowing down", End.TOO_FAST, ignored.end)
    }

    /** Such a turn cannot be saved by somebody who needs a second, but the end does not come out of nowhere. */
    @Test
    fun `slower comes well before the end even in a quick turn`() {
        for (view in views) for (lag in lags) {
            val turn = SlowCamera(view, 12f, lag, secondJoin = 3.5)
            assertTrue("view $view, lag $lag", turn.endedAt - turn.firstSlower!! > 1.5)
        }
    }

    @Test
    fun `an ordinary turn brings no slower`() {
        for (view in views) for (lag in listOf(0.3, 0.5)) for (speed in listOf(5f, 7f, 10f, 12f)) {
            val turn = SlowCamera(view, speed, lag, secondJoin = 1.0)
            assertEquals("view $view, lag $lag, speed $speed", End.COMPLETE, turn.end)
            assertNull("view $view, lag $lag, speed $speed", turn.firstSlower)
        }
    }

    @Test
    fun `slower for a slow camera does not flicker`() {
        var most = 0
        for (then in listOf(1 / 3f, 0f, 1f)) for (view in views) for (lag in lags) for (later in listOf(1.0, 2.0)) {
            for (speed in 8..36) {
                val turn = SlowCamera(view, speed / 2f, lag, secondJoin = 1.4, laterJoins = later, then = then)
                val name = "then $then, view $view, lag $lag, later $later, speed ${speed / 2f}"
                for ((shown, gone) in turn.slower) assertTrue("$name: ${turn.slower}", gone - shown > 0.97)
                for ((a, b) in turn.slower.zipWithNext()) assertTrue("$name: ${turn.slower}", b.first - a.second > 0.97)
                most = maxOf(most, turn.slower.size)
            }
        }
        assertTrue("It was shown again in some of them", most > 2)
    }

    @Test
    fun `too fast if the view has left the pending photo behind`() {
        for (sign in listOf(1f, -1f)) {
            val phone = Phone(latency = null)
            phone.arrive()
            phone.turn(60f * sign)
            assertNull("Where the photo was exposed is not known yet", phone.ended)
            assertTrue("It is to be joined", phone.arrive(at = 18f * sign))
            phone.hold(0.02)
            assertEquals(End.TOO_FAST, phone.last.end)
            assertTrue(!phone.last.takesPhoto)
            assertEquals("Both photos count", 68f, phone.last.covered, 0.01f)
        }
    }

    @Test
    fun `a photo that arrives too far from the one before does not count`() {
        val phone = Phone(latency = null)
        phone.arrive()
        phone.turn(45f)
        assertTrue("It is not to be joined", !phone.arrive(at = 39f))
        phone.hold(0.02)
        assertEquals(End.TOO_FAST, phone.last.end)
        assertEquals(50f, phone.last.covered, 0f)
    }

    @Test
    fun `complete only when the photo that reaches 180 degrees has arrived`() {
        val phone = Phone(latency = null)
        phone.arrive()
        repeat(7) {
            phone.turn(17f)
            phone.arrive()
        }
        phone.turn(20f)
        assertEquals("Due before a third, as it completes the turn", 130f, phone.photos.last().turn, 0.25f)
        assertNull(phone.ended)
        assertEquals(169f, phone.last.covered, 0.01f)
        phone.arrive(at = 131f)
        phone.hold(0.02)
        assertEquals(End.COMPLETE, phone.last.end)
        assertEquals(180f, phone.last.covered, 0f)
    }

    @Test
    fun `a photo that arrives after the end still counts`() {
        val phone = Phone(latency = null)
        phone.arrive()
        phone.turn(20f)
        phone.turn(-20f)
        assertEquals(End.TURNED_BACK, phone.last.end)
        assertEquals(50f, phone.last.covered, 0f)
        assertTrue(phone.arrive(at = 17f))
        phone.hold(0.02)
        assertEquals(End.TURNED_BACK, phone.last.end)
        assertEquals(67f, phone.last.covered, 0.01f)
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
    fun `level beyond 5 degrees of roll until below 4, upright and sideways`() {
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
                phone.roll = quarter + 4.2f * sign
                phone.hold(0.5)
                assertNull("$first", phone.shown(Hint.LEVEL).second)
                phone.roll = quarter + 3.8f * sign
                val back = phone.time
                phone.hold(0.5)
                assertEquals("$first", back, phone.shown(Hint.LEVEL).second!!, 0.03)
            }
        }
    }

    @Test
    fun `a hint stays for a second`() {
        for (rate in listOf(50, 10, 200)) {
            val phone = Phone(rate = rate)
            phone.turn(20f)
            phone.pitch = -4f
            phone.hold(0.1)
            phone.pitch = 0f
            phone.hold(2.0)
            val (shown, gone) = phone.shown(Hint.HIGHER)
            assertEquals("$rate calls a second", shown + 1, gone!!, 1.0 / rate + 0.01)

            val start = Phone(rate = rate)
            start.turn(10f, speed = 14f)
            start.hold(1.0)
            assertEquals("The first hint too", 1.0, start.shown(Hint.TURN).second!!, 1.0 / rate + 0.01)
        }
    }

    @Test
    fun `a first photo that leans asks for level`() {
        for (roll in listOf(8f, -98f)) {
            val phone = Phone(roll = roll)
            phone.hold(1.1)
            assertEquals("$roll", Hint.LEVEL, phone.last.hint)
        }
    }

    @Test
    fun `a repeated or earlier time does not stop slower`() {
        for (nanos in listOf(0L, -step)) {
            val phone = Phone(view = 100f)
            phone.turn(10f)
            phone.call(nanos, 0.2f)
            phone.never(Hint.SLOWER)
            phone.turn(20f, speed = 30f)
            assertEquals("$nanos ns", Hint.SLOWER, phone.last.hint)
        }
    }

    /** The speed wavers around the limit while the phone also leans. */
    @Test
    fun `no other hint comes between two slowers`() {
        val phone = Phone(view = 100f, roll = 8f)
        phone.turn(30f, speed = 20f)
        repeat(3) {
            phone.turn(1.5f, speed = 5f)
            phone.turn(6f, speed = 30f)
        }
        val (shown, gone) = phone.shown(Hint.SLOWER)
        assertNull("Shown since $shown", gone)
        val slower = phone.time
        phone.turn(10f, speed = 5f)
        // Below 80 percent after 0.19 s, and then a quarter of a second more.
        assertEquals(slower + 0.44, phone.shown(Hint.SLOWER).second!!, 0.06)
        assertEquals(Hint.LEVEL, phone.last.hint)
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

    private fun exposure(iso: Int?, shutterNs: Long?, lamps: Lamps? = null) =
        TurnPlanner.exposure(CameraReadings(iso, shutterNs, focusDioptres = 1f, lamps), lens)

    @Test
    fun `the shutter is shortened to a 200th of a second`() {
        assertEquals(ManualExposure(400, second / 200), exposure(100, second / 50))
        assertEquals(ManualExposure(200, second / 200), exposure(100, second / 100))
    }

    @Test
    fun `iso is rounded up so that the shutter is short enough`() {
        for ((iso, shutter) in listOf(100 to second / 60, 125 to second / 70, 101 to second / 125)) {
            val exposure = exposure(iso, shutter)!!
            assertTrue("$exposure", exposure.shutterNs <= second / 200)
            assertEquals("As bright", 1.0, exposure.iso * exposure.shutterNs.toDouble() / (iso * shutter), 0.0001)
        }
        assertEquals(334, exposure(100, second / 60)!!.iso)
    }

    @Test
    fun `iso is raised by 4 times at most and never above the limit`() {
        assertEquals(ManualExposure(400, second / 40), exposure(100, second / 10))
        assertEquals(ManualExposure(3_200, second / 100), exposure(1_600, second / 50))
        assertEquals(ManualExposure(3_200, second / 50), exposure(3_200, second / 50))
    }

    @Test
    fun `beyond the lens's own iso the shutter gets longer instead`() {
        assertEquals(ManualExposure(3_200, second / 25), exposure(6_400, second / 50))
        assertEquals(ManualExposure(3_200, second / 500), exposure(6_400, second / 1_000))
        assertEquals("As far as the lens can", ManualExposure(3_200, second), exposure(12_800, second / 2))
    }

    @Test
    fun `a short shutter stays`() {
        assertEquals(ManualExposure(100, second / 200), exposure(100, second / 200))
        assertEquals(ManualExposure(125, second / 1_000), exposure(125, second / 1_000))
    }

    @Test
    fun `under lamps the shutter is one pulse where iso can make up for it`() {
        assertEquals(ManualExposure(200, second / 100), exposure(100, second / 50, Lamps.HZ_50))
        assertEquals(ManualExposure(240, 8_333_333), exposure(100, second / 50, Lamps.HZ_60))
        assertEquals(ManualExposure(167, second / 100), exposure(100, second / 60, Lamps.HZ_50))
        assertEquals("In between", ManualExposure(500, second / 50), exposure(100, second / 10, Lamps.HZ_50))
        val short = TurnPlanner.fastest(exposure(100, second / 50)!!.shutterNs, 40f)
        assertEquals(short / 2, TurnPlanner.fastest(exposure(100, second / 50, Lamps.HZ_50)!!.shutterNs, 40f), 0.001f)
    }

    @Test
    fun `less than a pulse stays under lamps`() {
        for (lamps in Lamps.entries) for (shutter in listOf(second / 2_000, second / 200, second / 150)) {
            assertEquals(ManualExposure(100, shutter), exposure(100, shutter, lamps))
        }
        assertEquals(exposure(6_400, second / 1_000), exposure(6_400, second / 1_000, Lamps.HZ_50))
    }

    @Test
    fun `a usual shutter just under whole pulses takes them, if the lens can`() {
        assertEquals(ManualExposure(100, second / 100), exposure(100, 9_998_000, Lamps.HZ_50))
        assertEquals(ManualExposure(200, second / 100), exposure(100, 19_990_000, Lamps.HZ_50))
        assertEquals("Without more ISO", ManualExposure(3_199, second / 50), exposure(3_200, 19_995_000, Lamps.HZ_50))
        for (usual in listOf(9_998_000L, 19_995_000L)) {
            val short = lens.copy(shutterMaxNs = usual)
            assertEquals(
                "No longer than the lens can", ManualExposure(3_200, usual),
                TurnPlanner.exposure(CameraReadings(3_200, usual, focusDioptres = 1f, Lamps.HZ_50), short),
            )
        }
    }

    @Test
    fun `at the highest iso a usual shutter just above whole pulses loses the little that is over`() {
        assertEquals(ManualExposure(3_200, second / 50), exposure(3_200, 20_010_000, Lamps.HZ_50))
        assertEquals(ManualExposure(3_200, second / 50), exposure(3_200, 20_100_000, Lamps.HZ_50))
        assertEquals("Too much would be lost", ManualExposure(2_165, 30_000_000), exposure(3_200, 20_300_000, Lamps.HZ_50))
        assertEquals(ManualExposure(3_200, 16_666_666), exposure(3_200, 16_700_000, Lamps.HZ_60))
        assertEquals("Without lamps", ManualExposure(3_200, 20_010_000), exposure(3_200, 20_010_000))
    }

    @Test
    fun `without more iso the shutter takes the next pulse too`() {
        assertEquals(ManualExposure(2_400, second / 50), exposure(3_200, second * 3 / 200, Lamps.HZ_50))
        assertEquals(ManualExposure(3_072, 5 * 8_333_333), exposure(6_400, second / 50, Lamps.HZ_60))
        // 1/60 s in whole nanoseconds is a little more than two pulses, which is no reason for a third.
        assertEquals(ManualExposure(3_200, 16_666_666), exposure(3_200, 16_666_667, Lamps.HZ_60))
        val short = lens.copy(shutterMaxNs = second / 30)
        val readings = CameraReadings(3_200, second / 30, focusDioptres = 1f)
        assertEquals("The lens cannot", TurnPlanner.exposure(readings, short), TurnPlanner.exposure(readings.copy(lamps = Lamps.HZ_50), short))
    }

    @Test
    fun `photos under lamps are as bright as the preview`() {
        for (lamps in Lamps.entries) for (shutter in listOf(2_000, 500, 125, 100, 60, 50, 33, 15, 8).map { second / it }) {
            for (iso in listOf(100, 125, 333, 800, 1_600, 3_200, 5_000)) {
                val exposure = exposure(iso, shutter, lamps)!!
                val where = "$lamps, ISO $iso, $shutter ns: $exposure"
                if (exposure.shutterNs < lamps.pulseNs) {
                    assertTrue("Only if it was. $where", shutter < lamps.pulseNs)
                    if (iso <= lens.isoMax) assertEquals(where, ManualExposure(iso, shutter), exposure)
                } else {
                    assertEquals(where, 0L, exposure.shutterNs % lamps.pulseNs)
                }
                assertTrue(where, exposure.iso in lens.isoMin..lens.isoMax)
                assertEquals(where, 1.0, exposure.iso * exposure.shutterNs.toDouble() / (iso * shutter), 0.006)
            }
        }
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
