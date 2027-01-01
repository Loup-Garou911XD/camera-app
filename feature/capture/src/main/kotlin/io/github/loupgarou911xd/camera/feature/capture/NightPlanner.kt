// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.feature.capture

import io.github.loupgarou911xd.camera.core.camera.CameraReadings
import io.github.loupgarou911xd.camera.core.camera.LensCapabilities
import io.github.loupgarou911xd.camera.core.camera.ManualExposure
import io.github.loupgarou911xd.camera.core.camera.longestWithin
import kotlin.math.log2
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** [shots] of the same [exposure], merged and then brightened by [gain], or by up to [mostGain] if still very dark. */
internal data class NightPlan(val exposure: ManualExposure, val shots: Int, val gain: Float, val mostGain: Float)

/** Decides from what the automatic exposure uses. A brightness correction by the user is part of that. */
internal object NightPlanner {
    private const val SECOND = 1_000_000_000L

    /** ISO 800 at 1/16 s, as ISO times seconds. */
    private const val DARK = 50.0

    /** Longer, and a hand would blur single shots. */
    private const val HELD_NS = SECOND / 15
    private const val HELD_TOTAL_NS = 6 * SECOND
    private const val STILL_NS = SECOND
    private const val STILL_TOTAL_NS = 10 * SECOND

    private val SHOTS = 6..15

    /** So many stops below the limit, everything that helps is used. */
    private const val DEEP = 3.0

    /** Lying still. In the hand, short shots miss much light, and all of it is made up for up to [HELD_GAIN]. */
    private const val MOST_GAIN = 4f

    /** Chosen by eye from real shots of a very dark room. Long shots have less noise that could show. */
    private const val HELD_GAIN = 12f
    private const val STILL_GAIN = 28f

    private val CameraReadings.needed: Double?
        get() = iso?.let { iso -> shutterNs?.let { iso.toDouble() * it / SECOND } }

    /** [wasDark] keeps the answer steady while the light is close to the limit. */
    fun isDark(readings: CameraReadings, wasDark: Boolean): Boolean {
        val needed = readings.needed ?: return false
        return needed > if (wasDark) DARK / 2 else DARK
    }

    /** Null if the camera does not tell its exposure. */
    fun plan(readings: CameraReadings, isStill: Boolean, lens: LensCapabilities): NightPlan? {
        val needed = readings.needed ?: return null
        val depth = (log2(needed / DARK) / DEEP).coerceIn(0.0, 1.0)
        // Long shots need less ISO, which means less noise, so ISO only makes up for what is missing.
        val longest = minOf(if (isStill) STILL_NS else HELD_NS, lens.shutterMaxNs)
        val wantedNs = (needed / lens.isoMin * SECOND).toLong().coerceIn(minOf(lens.shutterMinNs, longest), longest)
        val shutter = readings.lamps.longestWithin(wantedNs, lens.shutterMaxNs)
        val iso = (needed * SECOND / shutter).roundToInt().coerceIn(lens.isoMin, lens.isoMax)
        val total = if (isStill) STILL_TOTAL_NS else HELD_TOTAL_NS
        val wanted = SHOTS.first + ((SHOTS.last - SHOTS.first) * depth).roundToInt()
        val shots = minOf(wanted.toLong(), total / shutter).toInt().coerceIn(SHOTS)
        // Deep darkness may look a little brighter than the camera would show it.
        val given = iso.toDouble() * shutter / SECOND
        val gain = (needed / given * 2.0.pow(depth)).toFloat().coerceIn(1f, if (isStill) MOST_GAIN else HELD_GAIN)
        val mostGain = gain * ((if (isStill) STILL_GAIN else HELD_GAIN) / gain).pow(depth.toFloat())
        return NightPlan(ManualExposure(iso, shutter), shots, gain, mostGain)
    }
}

/** Tells from the gyroscope whether the phone lies still or stands on a tripod. */
internal class Steadiness {
    private var calmSince: Long? = null
    private var newest = 0L

    /** Turning speeds around the three axes in radians per second. */
    fun add(x: Float, y: Float, z: Float, timeNs: Long) {
        // After a silence, nothing is known about the time in between.
        if (timeNs - newest > SILENCE_NS) calmSince = null
        newest = timeNs
        calmSince = if (sqrt(x * x + y * y + z * z) < CALM) calmSince ?: timeNs else null
    }

    fun isStill(nowNs: Long): Boolean {
        val since = calmSince ?: return false
        return newest - since >= LONG_ENOUGH_NS && nowNs - newest < SILENCE_NS
    }

    private companion object {
        /** Even a calm hand turns faster most of the time. */
        const val CALM = 0.03f
        const val LONG_ENOUGH_NS = 500_000_000L
        const val SILENCE_NS = 200_000_000L
    }
}
