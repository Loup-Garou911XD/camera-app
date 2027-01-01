// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.core.camera

import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.roundToLong

data class ManualExposure(val iso: Int, val shutterNs: Long)

sealed interface WhiteBalance {
    data object Auto : WhiteBalance

    /** Stays at what the camera chose last. */
    data object Locked : WhiteBalance

    /** [awbMode] is one of the lens's own presets. */
    data class Preset(val awbMode: Int) : WhiteBalance
    data class Temperature(val kelvin: Int) : WhiteBalance
}

/** What the user has taken over from the camera. Everything else stays automatic. */
data class ManualControls(
    val exposure: ManualExposure? = null,
    /** 0 is as far away as possible; larger values are closer. */
    val focusDioptres: Float? = null,
    val whiteBalance: WhiteBalance = WhiteBalance.Auto,
    /**
     * Holds automatic exposure, white balance and focus where they are, until it is taken off. Values set above
     * still count. Set it only once exposure has settled, see [CameraEngine.settle]. A session that is opened with
     * it set may hold a bad exposure, because the camera has not measured anything yet.
     */
    val lock: Boolean = false,
) {
    val holdsWhiteBalance get() = whiteBalance == WhiteBalance.Locked || lock && whiteBalance == WhiteBalance.Auto
}

/** Keeps every value within what [lens] offers, and drops what it cannot do at all. */
fun ManualControls.limitedTo(lens: LensCapabilities): ManualControls {
    val canLock = lock && lens.canLockExposure
    if (!lens.manualSensor) return ManualControls(lock = canLock)
    val balance = when (whiteBalance) {
        is WhiteBalance.Preset -> whiteBalance.takeIf { it.awbMode in lens.awbModes }
        is WhiteBalance.Temperature ->
            WhiteBalance.Temperature(whiteBalance.kelvin.coerceIn(TEMPERATURES)).takeIf { lens.canSetTemperature }

        // Without a lock for exposure, white balance can still be held by its own.
        WhiteBalance.Auto -> if (lock && !canLock && lens.canLockWhiteBalance) WhiteBalance.Locked else whiteBalance
        WhiteBalance.Locked -> whiteBalance
    }
    return ManualControls(
        exposure = exposure?.let {
            ManualExposure(
                it.iso.coerceIn(lens.isoMin, lens.isoMax),
                it.shutterNs.coerceIn(lens.shutterMinNs, lens.shutterMaxNs),
            )
        },
        focusDioptres = focusDioptres?.takeIf { lens.closestFocusDioptres > 0 }?.coerceIn(0f, lens.closestFocusDioptres),
        whiteBalance = balance ?: WhiteBalance.Auto,
        lock = canLock,
    )
}

/** In kelvin, the range the temperature slider covers. */
val TEMPERATURES = 2_000..10_000

/** A slow shutter would make the preview stutter, so ISO makes up for a quicker one where it can. */
fun previewExposure(wanted: ManualExposure, lens: LensCapabilities): ManualExposure {
    if (wanted.shutterNs <= SLOWEST_PREVIEW_NS) return wanted
    val iso = wanted.iso.toDouble() * wanted.shutterNs / SLOWEST_PREVIEW_NS
    return ManualExposure(iso.coerceAtMost(lens.isoMax.toDouble()).toInt(), SLOWEST_PREVIEW_NS)
}

private const val SLOWEST_PREVIEW_NS = 100_000_000L

/** The values a dial moves through: the usual thirds of a stop, and exactly what the lens can do at both ends. */
object ExposureSteps {
    private val SERIES = listOf(1.0, 1.25, 1.6, 2.0, 2.5, 3.2, 4.0, 5.0, 6.4, 8.0)

    fun shutter(lens: LensCapabilities): List<Long> {
        val second = 1_000_000_000.0
        val steps = (0..5).flatMap { power -> SERIES.map { it * 10.0.pow(power) } }
        val values = steps.map { second / it } + steps.map { second * it }
        return within(values.map { it.roundToLong() }, lens.shutterMinNs, lens.shutterMaxNs)
    }

    fun iso(lens: LensCapabilities): List<Int> {
        val values = (1..6).flatMap { power -> SERIES.map { (it * 10.0.pow(power)).roundToLong() } }
        return within(values, lens.isoMin.toLong(), lens.isoMax.toLong()).map { it.toInt() }
    }

    private fun within(values: List<Long>, min: Long, max: Long) =
        (values.filter { it in min..max } + min + max).distinct().sorted()
}

/** Some cameras brighten the picture after the sensor as well. [boost] is in percent. */
internal fun effectiveIso(iso: Int?, boost: Int?) = iso?.let { (it.toLong() * (boost ?: 100) / 100).toInt() }

/**
 * Whether the lens rests at the [wanted] distance. [asked] is the distance the preview was told, which counts only
 * without automatic focus. Then the first frames may come before the lens starts to move, whatever is [reported].
 */
internal fun hasLensArrived(wanted: Float?, asked: Float?, isAutomatic: Boolean, reported: Float?, isMoving: Boolean): Boolean {
    if (isMoving) return false
    if (!isAutomatic) return asked == wanted
    return wanted != null && reported != null && abs(reported - wanted) <= SAME_DISTANCE
}

/** In dioptres. Even with a wide aperture nobody sees the difference. */
private const val SAME_DISTANCE = 0.1f

/** What the camera is using at the moment. A value is null if the camera does not report it. */
data class CameraReadings(
    val iso: Int?,
    val shutterNs: Long?,
    val focusDioptres: Float?,
    /** Also null if there are no lamps that pulse. */
    val lamps: Lamps? = null,
)
