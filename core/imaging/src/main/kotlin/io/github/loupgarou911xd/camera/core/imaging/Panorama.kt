// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.core.imaging

import java.nio.ByteBuffer
import kotlin.math.PI
import kotlin.math.abs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

/**
 * Joins the photos of a turn to the left or to the right, one by one. All of them have the same size, exposure and
 * lens. [focalPixels] is the focal length in pixels of the photos, which may be off by a few percent.
 *
 * It keeps what has been joined and, until the second photo is there, a copy of the first. The pictures that are
 * passed in are not needed afterwards. Not to be used from several places at once.
 */
class Panorama(
    private val focalPixels: Float,
    private val width: Int,
    private val height: Int,
    private val mostPixels: Int = 24_000_000,
) {
    /** What stays the same for the whole turn, once the first photo has shown how the phone is held. */
    private class Turn(val start: Float, val cylinder: Cylinder, val columns: Int) {
        val placer = Placer(cylinder)
    }

    /** How the newest photo was drawn, and what the motion data had said about it. */
    private class Newest(val view: View, val said: Attitude)

    /** The first photo is drawn again if the second shows that the focal length was wrong. */
    private class First(val photo: YuvPicture, val small: Placer.SmallPhoto)

    private var turn: Turn? = null
    private var canvas: Canvas? = null
    private var newest: Newest? = null
    private var first: First? = null
    private val horizon = Horizon()
    private var focal = Fitted(View(LEVEL, focalPixels), 1 / (LENS_ERROR * LENS_ERROR))

    /** 1 to the right, -1 to the left, 0 as long as nobody knows. */
    private var direction = 0

    /** How the photos were drawn, with the yaw counted from the first, and the focal length in the end. */
    internal val found = mutableListOf<Attitude>()
    internal val focalFound get() = focal.view.focalPixels

    /** Lets tests act out too little memory before each step that needs much of it. */
    internal var beforeStep: () -> Unit = {}

    internal val cylinder get() = checkNotNull(turn).cylinder

    /** How many photos have been joined. */
    var shots = 0
        private set

    /** The angle from one end to the other, which includes the view of the first and the last photo. At most 180. */
    val degrees: Float
        get() {
            val canvas = canvas ?: return 0f
            return Math.toDegrees((canvas.to - canvas.from) / cylinder.pixelsPerRadian.toDouble()).toFloat()
        }

    /**
     * Joins one more photo. False if it does not fit: it looks up or down too steeply, shares too little with the one
     * before, or shows nothing new, as when 180 degrees are reached. Then nothing has changed.
     */
    suspend fun add(picture: YuvPicture, attitude: Attitude): Boolean {
        require(picture.width == width && picture.height == height) { "All photos must have the same size" }
        if (abs(attitude.pitch) > STEEPEST) return false
        val turn = turn ?: return start(picture, attitude)
        val said = attitude.turned(-turn.start)
        val newest = checkNotNull(newest)
        val canvas = checkNotNull(canvas)
        beforeStep()
        val photo = turn.placer.smaller(picture)
        beforeStep()
        val placed = place(turn, canvas, newest, photo, said) ?: return false
        val view = placed.view

        val outline = turn.placer.draw(photo, view)
        val shrink = photo.shrink
        val from = (outline.left + outline.spans.first()) * shrink
        val to = (outline.left + outline.spans.end()) * shrink
        val direction = if (direction != 0) direction else if (from + to > canvas.from + canvas.to) 1 else -1
        // Before the second photo there is no canvas for the whole turn yet.
        val left = if (shots > 1) canvas.left else if (direction > 0) canvas.from.even() else canvas.to.even() - turn.columns
        val gain = if (direction > 0) minOf(to, left + turn.columns) - canvas.to else canvas.from - maxOf(from, left)
        if (gain < (to - from) / LEAST_GAIN) return false

        // All large memory is taken before anything changes, so that the panorama is still there if there is too little.
        beforeStep()
        val whole = if (shots > 1) canvas else firstPiece(turn, canvas, newest, view.focalPixels).onto(left, turn.columns)
        beforeStep()
        val piece = turn.cylinder.project(picture, view.focalPixels, view.attitude)
        beforeStep()
        val joiner = Joiner.of(whole, piece, direction, turn.cylinder.pixelsPerRadian) ?: return false
        beforeStep()
        joiner.prepare()
        // From here on the canvas changes, so it must not be left halfway.
        withContext(NonCancellable) {
            joiner.draw()
            this@Panorama.canvas = whole
            this@Panorama.newest = Newest(view, said)
            this@Panorama.direction = direction
            focal = placed
            found += view.attitude
            horizon.add(view.attitude, said)
            first = null
            shots++
        }
        return true
    }

    private suspend fun start(picture: YuvPicture, attitude: Attitude): Boolean {
        val m = attitude.matrix
        val isWidthUpright = abs(m[3]) > abs(m[4])
        val best = Cylinder.sizeFor(
            focalPixels, width, height, isUpright = isWidthUpright == (width >= height), mostPixels, attitude.pitch,
        )
        val whole = 4 * Placer.shrinkFor(best.pixelsPerRadian)
        val cylinder = Cylinder(best.pixelsPerRadian, best.height / whole * whole, best.pitch)
        val columns = minOf((PI * cylinder.pixelsPerRadian).toInt(), mostPixels / cylinder.height).even()
        val turn = Turn(attitude.yaw, cylinder, columns)
        val said = attitude.turned(-attitude.yaw)
        beforeStep()
        val canvas = Canvas(cylinder.project(picture, focalPixels, said))
        beforeStep()
        val copies = First(picture.copied(), turn.placer.smaller(picture))
        beforeStep()
        // A steep photo can be wider than the whole panorama may get.
        val fitting = if (canvas.width <= columns) canvas else canvas.onto((canvas.left + (canvas.width - columns) / 2).even(), columns)
        this.canvas = fitting
        first = copies
        newest = Newest(View(said, focalPixels), said)
        this.turn = turn
        shots = 1
        found += said
        horizon.add(said, said)
        return true
    }

    /** Where the motion data see the new photo from the one before, and then where the pictures fit best. */
    private suspend fun place(turn: Turn, canvas: Canvas, newest: Newest, photo: Placer.SmallPhoto, said: Attitude): Fitted? {
        val was = newest.view.attitude
        val guess = Attitude.of(
            was.yaw + turnBetween(newest.said.yaw, said.yaw),
            was.pitch + said.pitch - newest.said.pitch,
            was.roll + turnBetween(newest.said.roll, said.roll),
        )
        val sureness = if (shots <= PAIRS_FOR_LENS) focal.focalSureness else Placer.FIXED
        val view = View(guess, focal.view.focalPixels)
        first?.let { first ->
            return turn.placer.place(photo, view, sureness, { View(was, it) }) { turn.placer.draw(first.small, View(was, it)) }
        }
        val reach = (2 * maxOf(width, height) / focalPixels * turn.cylinder.pixelsPerRadian).toInt()
        val copy = if (direction > 0) {
            turn.placer.copy(canvas, canvas.to - reach, canvas.to)
        } else {
            turn.placer.copy(canvas, canvas.from, canvas.from + reach)
        }
        return turn.placer.place(photo, view, sureness, { newest.view }) { copy }
    }

    private suspend fun firstPiece(turn: Turn, drawn: Canvas, newest: Newest, lens: Float): Canvas =
        if (lens == newest.view.focalPixels) {
            drawn
        } else {
            Canvas(turn.cylinder.project(checkNotNull(first).photo, lens, newest.view.attitude))
        }

    /** A small picture of what is there so far, [height] pixels high. What is not known yet is transparent. */
    fun strip(height: Int): Strip {
        require(height > 0)
        val canvas = checkNotNull(canvas) { "No photo yet" }
        val from = canvas.from
        val step = canvas.height.toFloat() / height
        val width = maxOf(1, ((canvas.to - from) / step).toInt())
        val argb = IntArray(width * height)
        for (y in 0 until height) for (x in 0 until width) {
            var red = 0
            var green = 0
            var blue = 0
            var count = 0
            for (i in 0 until SAMPLES * SAMPLES) {
                val column = from - canvas.left + ((x + (i % SAMPLES + 0.5f) / SAMPLES) * step).toInt()
                val row = ((y + (i / SAMPLES + 0.5f) / SAMPLES) * step).toInt()
                if (column >= canvas.width || row < canvas.spans.top[column] || row >= canvas.spans.bottom[column]) continue
                val colour = canvas.colourAt(column, row)
                red += colour shr 16 and 0xFF
                green += colour shr 8 and 0xFF
                blue += colour and 0xFF
                count++
            }
            if (count * 2 < SAMPLES * SAMPLES) continue
            argb[y * width + x] = (0xFF shl 24) or (red / count shl 16) or (green / count shl 8) or (blue / count)
        }
        return Strip(width, height, argb)
    }

    /**
     * The largest part without empty borders, with a level horizon. Nothing should be added as long as it is in use,
     * since it is no copy.
     */
    suspend fun finish(): JoinedPicture {
        val canvas = checkNotNull(canvas) { "No photo yet" }
        return withContext(Dispatchers.Default) {
            val levelling = Levelling.of(canvas, cylinder, horizon.up())
            val area = levelling?.spans()?.largestArea()
            if (area != null) {
                JoinedPicture(canvas, area, levelling)
            } else {
                JoinedPicture(canvas, checkNotNull(canvas.spans.largestArea()), null)
            }
        }
    }

    private fun Int.even() = this - (this and 1)

    private companion object {
        /** In degrees. A steeper photo would become very wide on a cylinder. */
        const val STEEPEST = 45f

        /** A photo must add at least this part of its width. */
        const val LEAST_GAIN = 50

        /** The usual error of the focal length, as a share, and how many pairs of photos correct it. */
        const val LENS_ERROR = 0.02
        const val PAIRS_FOR_LENS = 3

        /** Along each side of a pixel of the strip. */
        const val SAMPLES = 3
        val LEVEL = Attitude.of(0f, 0f, 0f)
    }
}

/** Pixels from top left to bottom right. */
class Strip(val width: Int, val height: Int, val argb: IntArray)

/** The finished panorama. Its rows may be read at the same time. */
class JoinedPicture internal constructor(
    private val canvas: Canvas,
    private val area: Area,
    private val levelling: Levelling?,
) : Finish {
    val width get() = area.width
    val height get() = area.height

    /** Its first column and row on the cylinder. */
    internal val left get() = canvas.left + area.left
    internal val top get() = area.top

    override fun row(y: Int, argb: IntArray) {
        if (levelling != null) {
            levelling.draw(area.top + y, area.left, width, argb)
        } else {
            for (x in 0 until width) argb[x] = canvas.colourAt(area.left + x, area.top + y)
        }
    }
}

private fun Canvas.colourAt(column: Int, row: Int): Int {
    val c = row / 2 * (width / 2) + column / 2
    return colourOf(luma[row * width + column], u[c], v[c])
}

/** Full range, as cameras deliver it. */
internal fun colourOf(luma: Byte, u: Byte, v: Byte): Int {
    val y = luma.toInt() and 0xFF
    val cb = (u.toInt() and 0xFF) - 128
    val cr = (v.toInt() and 0xFF) - 128
    val red = (y + (cr * 359 + 128 shr 8)).coerceIn(0, 255)
    val green = (y - (cb * 88 + cr * 183 + 128 shr 8)).coerceIn(0, 255)
    val blue = (y + (cb * 454 + 128 shr 8)).coerceIn(0, 255)
    return (0xFF shl 24) or (red shl 16) or (green shl 8) or blue
}

/** A copy without padding, for when the camera takes its picture back. */
private suspend fun YuvPicture.copied(): YuvPicture {
    val luma = ByteArray(width * height)
    val half = width / 2
    val u = ByteArray(half * (height / 2))
    val v = ByteArray(half * (height / 2))
    inRows(height) { rows -> for (row in rows) y.copyRow(row, yStride, 1, width, luma, row * width, NOTHING) }
    inRows(height / 2) { rows ->
        val line = ByteArray(uvStride)
        for (row in rows) {
            this@copied.u.copyRow(row, uvStride, uvPixelStride, half, u, row * half, line)
            this@copied.v.copyRow(row, uvStride, uvPixelStride, half, v, row * half, line)
        }
    }
    return YuvPicture(width, height, ByteBuffer.wrap(luma), width, ByteBuffer.wrap(u), ByteBuffer.wrap(v), half, 1)
}

private val NOTHING = ByteArray(0)
