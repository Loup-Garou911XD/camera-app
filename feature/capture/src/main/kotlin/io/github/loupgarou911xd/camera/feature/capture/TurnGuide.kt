// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.feature.capture

import io.github.loupgarou911xd.camera.core.camera.CameraReadings
import io.github.loupgarou911xd.camera.core.camera.Lamps
import io.github.loupgarou911xd.camera.core.camera.LensCapabilities
import io.github.loupgarou911xd.camera.core.camera.ManualExposure
import io.github.loupgarou911xd.camera.core.camera.longestWithin
import io.github.loupgarou911xd.camera.core.imaging.Attitude
import io.github.loupgarou911xd.camera.core.imaging.turnBetween
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.roundToInt

/**
 * What to do now. [covered] is how many degrees the photos that were taken cover, their own width included. The
 * [direction] is null until the phone has turned far enough to tell. With an [end] the turn is over.
 */
data class Advice(
    val takesPhoto: Boolean,
    val hint: Hint?,
    val covered: Float,
    val direction: Direction?,
    val end: End?,
)

/** What to tell the person who turns. */
enum class Hint {
    /** Start turning, to either side. */
    TURN,
    SLOWER,

    /** The phone points lower than at the first photo and should be aimed higher. */
    HIGHER,

    /** The phone points higher than at the first photo and should be aimed lower. */
    LOWER,

    /** The phone leans to one side. */
    LEVEL,
}

enum class Direction { LEFT, RIGHT }

enum class End { COMPLETE, TURNED_BACK, STOOD_STILL, TOO_FAST }

/**
 * Follows one turn from how the phone is held, starting with the first photo. [viewDegrees] is how wide one photo
 * is in the direction of the turn. Faster than [blurDegreesPerSecond], photos would blur.
 *
 * [on] is told where the phone is now and answers when to take a photo. [took] is told where each photo was really
 * taken. No photo is due while the one before has not arrived. If the phone goes on meanwhile, the hint is to turn
 * slower, as it is for blur.
 *
 * Both must be called from one thread. Every photo that was asked for needs a [took], or the caller must end the
 * turn. An end is only reported by [on], so without further calls there is none: the caller needs its own timeout.
 */
internal class TurnGuide(private val viewDegrees: Float, private val blurDegreesPerSecond: Float) {
    private var first: Attitude? = null

    /** The held roll of the first photo, to the nearest quarter turn: upright or sideways. */
    private var upright = 0f

    /** When [speed] was last brought up to date, and how far the phone had turned then. */
    private var time = 0L
    private var timedAt = 0f

    /** To the right since the first photo. It goes on beyond 180 degrees either way. */
    private var turned = 0f
    private var direction: Direction? = null

    /** How far the phone has come in the [direction] of the turn. */
    private var furthest = 0f

    /** Where the last photo was taken and the outermost ones, counted like [turned]. */
    private var lastAt: Float? = null
    private var leftmost = 0f
    private var rightmost = 0f

    /** A photo was asked for and has not arrived. */
    private var pending = false
    private var arrived = false

    /** A photo arrived that shares too little with the one before to be joined to it. */
    private var missed = false

    /** Degrees per second to the right, smoothed so that shaking hands hardly count. */
    private var speed = 0f
    private var movedTo = 0f
    private var movedAt = 0L

    /** The phone moves on in the direction of the turn. */
    private var movesOn = false
    private var tooFast = false
    private var tooLow = false
    private var tooHigh = false
    private var leaning = false
    private var slowerAt: Long? = null
    private var slowerGoneAt: Long? = null
    private var hint: Hint? = null
    private var hintSince = 0L

    private var end: End? = null

    private val covered: Float
        get() = if (lastAt == null) 0f else minOf(MOST_COVERED, viewDegrees + rightmost - leftmost)

    /**
     * A photo has arrived, taken as [attitude] says at the middle of its exposure. That may be a little before what
     * [on] saw last.
     *
     * Returns whether the photo is to be joined to the panorama. It is not if it shares too little with the one
     * before, and [on] then ends the turn as [End.TOO_FAST]. The turn can also end that way after a photo that is to
     * be joined, if the phone has since gone too far beyond it.
     */
    fun took(attitude: Attitude): Boolean {
        val first = first ?: return false
        pending = false
        arrived = true
        val at = turned + turnBetween(first.yaw + turned, attitude.yaw)
        val last = lastAt
        if (last != null && abs(at - last) > viewDegrees * (1 - LEAST_SHARED)) {
            missed = true
            return false
        }
        leftmost = if (last == null) at else minOf(leftmost, at)
        rightmost = if (last == null) at else maxOf(rightmost, at)
        lastAt = at
        return true
    }

    fun on(attitude: Attitude, timeNs: Long): Advice {
        end?.let { return Advice(false, null, covered, direction, it) }
        val first = first ?: return start(attitude, timeNs)

        turned += turnBetween(first.yaw + turned, attitude.yaw)
        // A time that is not later says nothing about speed. The movement counts with the next one.
        if (timeNs > time) {
            val seconds = (timeNs - time) / 1e9f
            speed += (1 - exp(-seconds / SMOOTHING_S)) * ((turned - timedAt) / seconds - speed)
            time = timeNs
            timedAt = turned
        }
        if (abs(turned - movedTo) >= MOVED) {
            movedTo = turned
            movedAt = timeNs
        }
        if (direction == null && abs(turned) >= DECIDED) {
            direction = if (turned > 0) Direction.RIGHT else Direction.LEFT
        }
        val sign = when (direction) {
            Direction.RIGHT -> 1f
            Direction.LEFT -> -1f
            null -> 0f
        }
        val along = sign * turned
        furthest = maxOf(furthest, along)

        // How far the phone is past the last photo, and how much one taken now would make the panorama cover.
        val past = along - sign * (lastAt ?: 0f)
        val reached = viewDegrees + along - minOf(sign * leftmost, sign * rightmost)
        val free = direction != null && !pending
        var takes = false
        end = when {
            covered >= MOST_COVERED -> End.COMPLETE
            missed || free && past > viewDegrees * (1 - LEAST_SHARED) -> End.TOO_FAST
            furthest - along > viewDegrees / 3 -> End.TURNED_BACK
            timeNs - movedAt >= STILL_NS -> End.STOOD_STILL
            else -> {
                // The last photo may be due early, if it completes the turn.
                takes = free && (past >= viewDegrees / 3 || reached >= MOST_COVERED && past >= MOVED)
                null
            }
        }
        // The next place was passed while the camera was still busy with the last photo.
        val heldBack = arrived && takes && past >= viewDegrees / 3
        arrived = false
        // It is still busy, and much further on that photo would share too little with the one before.
        val fallsBehind = pending && past > viewDegrees * FAR_PAST
        // Slowing down helps nobody who has stopped.
        movesOn = sign * speed > if (movesOn) STOPPED else MOVING
        if (takes) pending = true
        if (end != null) return Advice(false, null, covered, direction, end)
        val wanted = wanted(attitude, first)
        show(if ((heldBack || fallsBehind) && movesOn && !justGone(timeNs)) Hint.SLOWER else wanted, timeNs)
        return Advice(takes, hint, covered, direction, null)
    }

    private fun start(attitude: Attitude, timeNs: Long): Advice {
        first = attitude
        upright = (attitude.roll / QUARTER).roundToInt() * QUARTER
        time = timeNs
        movedAt = timeNs
        show(Hint.TURN, timeNs)
        pending = true
        return Advice(true, hint, 0f, null, null)
    }

    private fun wanted(attitude: Attitude, first: Attitude): Hint? {
        tooFast = abs(speed) > blurDegreesPerSecond * if (tooFast) SLOW_ENOUGH else 1f
        val up = attitude.pitch - first.pitch
        tooLow = -up > if (tooLow) NEAR_LINE else OFF_LINE
        tooHigh = up > if (tooHigh) NEAR_LINE else OFF_LINE
        leaning = abs(turnBetween(upright, attitude.roll)) > if (leaning) NEARLY_LEVEL else LEANING
        return when {
            tooFast -> Hint.SLOWER
            tooLow -> Hint.HIGHER
            tooHigh -> Hint.LOWER
            leaning -> Hint.LEVEL
            direction == null -> Hint.TURN
            else -> null
        }
    }

    /** With every photo the camera can fall behind and catch up, which must not make the hint flicker. */
    private fun justGone(timeNs: Long) = hint != Hint.SLOWER && slowerGoneAt?.let { timeNs - it < HINT_NS } == true

    /** A hint stays long enough to be read and spoken. Only the one to turn slower cannot wait. */
    private fun show(wanted: Hint?, timeNs: Long) {
        if (wanted == Hint.SLOWER) slowerAt = timeNs
        if (wanted == hint) return
        // At a speed around the limit, no other hint comes in between.
        val justSlower = slowerAt?.let { timeNs - it < QUIET_NS } == true
        if (wanted != null && wanted != Hint.SLOWER && justSlower) return
        if (hint != null && wanted != Hint.SLOWER && timeNs - hintSince < HINT_NS) return
        if (hint == Hint.SLOWER) slowerGoneAt = timeNs
        hint = wanted
        hintSince = timeNs
    }

    private companion object {
        const val MOST_COVERED = 180f
        const val QUARTER = 90f

        /** Two photos share at least this much of their width. */
        const val LEAST_SHARED = 0.25f

        /**
         * This much of the view past the last photo, a third being where the next one is due, the phone is ahead of the
         * camera. Later, a person could not slow down in time.
         */
        const val FAR_PAST = 0.5f

        /** So many degrees tell the direction. */
        const val DECIDED = 3f

        /** Less than this within [STILL_NS] is standing still. */
        const val MOVED = 1f
        const val STILL_NS = 10_000_000_000L

        /** In degrees per second. In between, trembling hands change nothing. */
        const val MOVING = 1.5f
        const val STOPPED = 1f

        const val SMOOTHING_S = 0.25f
        const val SLOW_ENOUGH = 0.8f
        const val OFF_LINE = 3f
        const val NEAR_LINE = 2f
        const val LEANING = 5f
        const val NEARLY_LEVEL = 4f
        const val HINT_NS = 1_000_000_000L
        const val QUIET_NS = 250_000_000L
    }
}

/** How the photos of a turn are exposed, and how fast the turn may be for that. */
internal object TurnPlanner {
    private const val SECOND = 1_000_000_000L
    private const val SHORT_NS = SECOND / 200

    /**
     * How many times the ISO may rise for a shorter shutter. Under lamps it can become almost 8 times, where the shutter
     * is cut from just under two pulses to one.
     */
    private const val MOST_RAISE = 4
    private const val BLUR_PIXELS = 3f

    /**
     * The exposure the camera uses now, with a shorter shutter where a higher ISO can make up for it. The camera may
     * brighten beyond the lens's own ISO. Photos must be as bright as the preview, so the shutter then gets longer,
     * and the turn has to be slower. Under lamps, the shutter stays open for whole pulses, unless the camera's own is
     * shorter than one. Null if the camera does not tell its exposure or takes none by hand.
     */
    fun exposure(readings: CameraReadings, lens: LensCapabilities): ManualExposure? {
        if (!lens.manualSensor) return null
        val iso = readings.iso ?: return null
        val shutter = readings.shutterNs ?: return null
        return readings.lamps?.let { inWholePulses(iso, shutter, it, lens) } ?: usual(iso, shutter, lens)
    }

    private fun usual(iso: Int, shutter: Long, lens: LensCapabilities): ManualExposure {
        if (iso > lens.isoMax) {
            return ManualExposure(lens.isoMax, minOf(iso * shutter / lens.isoMax, lens.shutterMaxNs))
        }
        // Rounded up, so that the shutter is not left a little longer than wanted.
        val needed = (iso * shutter + SHORT_NS - 1) / SHORT_NS
        val raised = needed.coerceIn(iso.toLong(), iso.toLong() * MOST_RAISE).toInt().coerceIn(lens.isoMin, lens.isoMax)
        return ManualExposure(raised, iso * shutter / raised)
    }

    /** Null if the lens cannot do it without making the photos visibly darker. */
    private fun inWholePulses(iso: Int, shutter: Long, lamps: Lamps, lens: LensCapabilities): ManualExposure? {
        val light = iso * shutter
        // Rounded down, so that the shutter is not left a little shorter than one pulse.
        val raised = (light / lamps.pulseNs).coerceIn(iso.toLong(), iso.toLong() * MOST_RAISE).toInt().coerceIn(lens.isoMin, lens.isoMax)
        val between = light / raised
        val whole = lamps.longestWithin(between, lens.shutterMaxNs)
        // Less than a pulse cannot be helped. It is the camera's own shutter, or as near to it as the lens can come.
        if (whole < lamps.pulseNs) return ManualExposure(raised, minOf(between, lens.shutterMaxNs))
        // At the highest ISO, the light of a usual shutter that is hardly longer may be lost.
        val enough = listOf(whole, whole + lamps.pulseNs).firstOrNull { light.toDouble() / lens.isoMax <= it + lamps.toleranceNs }
        if (enough == null || enough > lens.shutterMaxNs) return null
        return ManualExposure((light.toDouble() / enough).roundToInt().coerceIn(lens.isoMin, lens.isoMax), enough)
    }

    /** The speed in degrees per second at which a picture of [pixelsPerDegree] blurs by 3 pixels. */
    fun fastest(shutterNs: Long, pixelsPerDegree: Float): Float = BLUR_PIXELS * SECOND / (pixelsPerDegree * shutterNs)
}
