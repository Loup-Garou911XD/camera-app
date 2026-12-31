// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.feature.capture

import io.github.loupgarou911xd.camera.core.camera.CameraReadings
import io.github.loupgarou911xd.camera.core.camera.LensCapabilities
import io.github.loupgarou911xd.camera.core.camera.ManualExposure
import io.github.loupgarou911xd.camera.core.imaging.Attitude
import io.github.loupgarou911xd.camera.core.imaging.turnBetween
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.roundToInt

/**
 * What to do now. [covered] is how many degrees the panorama covers, the width of the photos included. The
 * [direction] is null until the phone has turned far enough to tell. With an [end] the turn is over, and
 * [takesPhoto] may still ask for one last photo.
 */
internal data class Advice(
    val takesPhoto: Boolean,
    val hint: Hint?,
    val covered: Float,
    val direction: Direction?,
    val end: End?,
)

/** What to tell the person who turns. */
internal enum class Hint {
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

internal enum class Direction { LEFT, RIGHT }

internal enum class End { COMPLETE, TURNED_BACK, STOOD_STILL, TOO_FAST }

/**
 * Follows one turn from how the phone is held, starting with the first photo. [viewDegrees] is how wide one photo
 * is in the direction of the turn. Faster than [blurDegreesPerSecond], photos would blur.
 */
internal class TurnGuide(private val viewDegrees: Float, private val blurDegreesPerSecond: Float) {
    private var first: Attitude? = null

    /** The held roll of the first photo, to the nearest quarter turn: upright or sideways. */
    private var upright = 0f
    private var time = 0L

    /** To the right since the first photo. It goes on beyond 180 degrees either way. */
    private var turned = 0f
    private var direction: Direction? = null

    /** These two count in the [direction] of the turn. */
    private var furthest = 0f
    private var photoAt = 0f

    /** Degrees per second to the right, smoothed so that shaking hands hardly count. */
    private var speed = 0f
    private var movedTo = 0f
    private var movedAt = 0L

    private var tooFast = false
    private var tooLow = false
    private var tooHigh = false
    private var hint: Hint? = null
    private var hintSince = 0L

    private var ended: Advice? = null

    fun on(attitude: Attitude, timeNs: Long): Advice {
        ended?.let { return it }
        val first = first ?: return start(attitude, timeNs)

        val step = turnBetween(first.yaw + turned, attitude.yaw)
        val seconds = (timeNs - time) / 1e9f
        time = timeNs
        turned += step
        speed += (1 - exp(-seconds / SMOOTHING_S)) * (step / seconds - speed)
        if (abs(turned - movedTo) >= MOVED) {
            movedTo = turned
            movedAt = timeNs
        }
        if (direction == null && abs(turned) >= DECIDED) {
            direction = if (turned > 0) Direction.RIGHT else Direction.LEFT
        }
        val along = when (direction) {
            Direction.RIGHT -> turned
            Direction.LEFT -> -turned
            null -> 0f
        }
        furthest = maxOf(furthest, along)

        var takes = false
        var end: End? = null
        val due = along - photoAt >= viewDegrees / 3
        when {
            furthest - along > viewDegrees / 3 -> end = End.TURNED_BACK
            due && along - photoAt > viewDegrees * (1 - LEAST_SHARED) -> end = End.TOO_FAST
            viewDegrees + furthest >= MOST_COVERED -> {
                end = End.COMPLETE
                // The last photo reaches the full width, unless one was just taken here.
                takes = along - photoAt >= MOVED
            }
            timeNs - movedAt >= STILL_NS -> end = End.STOOD_STILL
            else -> takes = due
        }
        if (takes) photoAt = along

        // What was skipped over by turning too fast is not part of the panorama.
        val covered = minOf(MOST_COVERED, viewDegrees + if (end == End.TOO_FAST) photoAt else furthest)
        if (end != null) {
            ended = Advice(false, null, covered, direction, end)
            return Advice(takes, null, covered, direction, end)
        }
        show(wanted(attitude, first), timeNs)
        return Advice(takes, hint, covered, direction, null)
    }

    private fun start(attitude: Attitude, timeNs: Long): Advice {
        first = attitude
        upright = (attitude.roll / QUARTER).roundToInt() * QUARTER
        time = timeNs
        movedAt = timeNs
        show(Hint.TURN, timeNs)
        return Advice(true, hint, viewDegrees, null, null)
    }

    private fun wanted(attitude: Attitude, first: Attitude): Hint? {
        tooFast = abs(speed) > blurDegreesPerSecond * if (tooFast) SLOW_ENOUGH else 1f
        val up = attitude.pitch - first.pitch
        tooLow = -up > if (tooLow) NEAR_LINE else OFF_LINE
        tooHigh = up > if (tooHigh) NEAR_LINE else OFF_LINE
        return when {
            tooFast -> Hint.SLOWER
            tooLow -> Hint.HIGHER
            tooHigh -> Hint.LOWER
            abs(turnBetween(upright, attitude.roll)) > LEANING -> Hint.LEVEL
            direction == null -> Hint.TURN
            else -> null
        }
    }

    /** A hint stays long enough to be read and spoken. Only the one about blur cannot wait. */
    private fun show(wanted: Hint?, timeNs: Long) {
        if (wanted == hint) return
        if (hint != null && wanted != Hint.SLOWER && timeNs - hintSince < HINT_NS) return
        hint = wanted
        hintSince = timeNs
    }

    private companion object {
        const val MOST_COVERED = 180f
        const val QUARTER = 90f

        /** Two photos share at least this much of their width. */
        const val LEAST_SHARED = 0.25f

        /** So many degrees tell the direction. */
        const val DECIDED = 3f

        /** Less than this within [STILL_NS] is standing still. */
        const val MOVED = 1f
        const val STILL_NS = 10_000_000_000L

        const val SMOOTHING_S = 0.25f
        const val SLOW_ENOUGH = 0.8f
        const val OFF_LINE = 3f
        const val NEAR_LINE = 2f
        const val LEANING = 5f
        const val HINT_NS = 1_000_000_000L
    }
}

/** How the photos of a turn are exposed, and how fast the turn may be for that. */
internal object TurnPlanner {
    private const val SECOND = 1_000_000_000L
    private const val SHORT_NS = SECOND / 200
    private const val MOST_RAISE = 4.0
    private const val BLUR_PIXELS = 3f

    /**
     * The exposure the camera uses now, with a shorter shutter where a higher ISO can make up for it. Null if the
     * camera does not tell its exposure or takes none by hand.
     */
    fun exposure(readings: CameraReadings, lens: LensCapabilities): ManualExposure? {
        if (!lens.manualSensor) return null
        val iso = readings.iso ?: return null
        val shutter = readings.shutterNs ?: return null
        val raise = (shutter.toDouble() / SHORT_NS).coerceIn(1.0, MOST_RAISE)
        val raised = (iso * raise).toInt().coerceIn(lens.isoMin, lens.isoMax)
        // The camera may brighten beyond the sensor's own ISO. The shutter still never gets longer.
        return ManualExposure(raised, minOf(shutter, iso * shutter / raised))
    }

    /** The speed in degrees per second at which a picture of [pixelsPerDegree] blurs by 3 pixels. */
    fun fastest(shutterNs: Long, pixelsPerDegree: Float): Float = BLUR_PIXELS * SECOND / (pixelsPerDegree * shutterNs)
}
