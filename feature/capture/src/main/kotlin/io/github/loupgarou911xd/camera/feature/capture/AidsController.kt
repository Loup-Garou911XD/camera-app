// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.feature.capture

import android.media.Image
import io.github.loupgarou911xd.camera.core.camera.EngineState
import io.github.loupgarou911xd.camera.core.camera.Facing
import io.github.loupgarou911xd.camera.core.camera.LensCapabilities
import io.github.loupgarou911xd.camera.core.media.canStraighten
import io.github.loupgarou911xd.camera.core.settings.AppSettings
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class AidState(
    /** An aid is on, but the camera cannot deliver frames for it next to its other outputs. */
    val unavailable: Boolean = false,
    /** How many pixels have each brightness, from black to white. Null while the histogram is off. */
    val histogram: IntArray? = null,
    /** What peaking and zebra draw over the preview. */
    val marks: MarkedPicture? = null,
)

/** Colours for the pixels of a live frame, which is not turned like the preview. Unmarked pixels are 0. */
class MarkedPicture(val width: Int, val height: Int, val pixels: IntArray)

/** Where up is, as Android's sensors report it: along the phone's right, top and front, in m/s². */
data class Gravity(val x: Float, val y: Float, val z: Float)

/** Everything the aids can be asked for. */
interface AidActions {
    fun onHistogram(on: Boolean) = Unit
    fun onPeaking(on: Boolean) = Unit
    fun onZebra(on: Boolean) = Unit

    /** Null means that the sensor is off. */
    fun onGravity(gravity: Gravity?) = Unit
}

/** Without focus to adjust, there is nothing for peaking to show. */
internal val LensCapabilities.canPeak get() = closestFocusDioptres > 0

/** Looks at live frames while an aid is on. The analyzer belongs to the scanner in scan mode. */
class AidsController(private val context: ShotContext) : AidActions {
    private data class Aids(val histogram: Boolean, val peaking: Boolean, val zebra: Boolean)

    internal var background: CoroutineDispatcher = Dispatchers.Default
    internal var timeSource: TimeSource = TimeSource.Monotonic

    private val _state = MutableStateFlow(AidState())
    val state: StateFlow<AidState> = _state.asStateFlow()

    private val frames = Channel<LumaFrame>(capacity = 1)
    private val isIdle = AtomicBoolean()

    /** Used only on the camera's thread. */
    private var nextDue: TimeMark? = null

    private var autoLevel = false
    private var gravity: Gravity? = null

    private val onImage: (Image) -> Unit = { image -> offer { LumaFrame.copyOf(image) } }

    init {
        context.scope.launch { wantedAids().collectLatest { if (it != null) run(it) } }
        context.scope.launch { context.settings.settings.collect { autoLevel = it.autoLevel } }
    }

    /** Null while no frames are needed. */
    private fun wantedAids(): Flow<Aids?> = combine(context.cameras, context.settings.settings) { camera, settings ->
        val lens = camera.lens
        if (!camera.isOpen || !camera.mode.takesPhotos || lens == null) return@combine null
        Aids(settings.histogram, settings.peaking && lens.canPeak, settings.zebra)
            .takeIf { it.histogram || it.peaking || it.zebra }
    }.distinctUntilChanged()

    private suspend fun run(aids: Aids) {
        context.engine.setAnalyzer(onImage)
        try {
            coroutineScope {
                launch { watchLiveFrames() }
                analyse(aids)
            }
        } finally {
            isIdle.set(false)
            context.engine.removeAnalyzer(onImage)
            _state.value = AidState()
        }
    }

    private suspend fun watchLiveFrames() {
        val refused = combine(context.engine.state, context.engine.liveFrames) { engine, live ->
            engine == EngineState.Previewing && !live
        }
        refused.collect { missing -> _state.update { it.copy(unavailable = missing) } }
    }

    private suspend fun analyse(aids: Aids) {
        // One may be left from before the camera was last reopened.
        frames.tryReceive()
        while (true) {
            isIdle.set(true)
            val frame = frames.receive()
            val seen = withContext(background) { look(frame, aids) }
            _state.update { it.copy(histogram = seen.histogram, marks = seen.marks) }
        }
    }

    /** Called on the camera's thread, so it only copies the picture. Skips it while busy or if it comes too soon. */
    internal fun offer(picture: () -> LumaFrame) {
        val due = nextDue
        if (due != null && !due.hasPassedNow()) return
        if (!isIdle.compareAndSet(true, false)) return
        // Counting from when the frame was due keeps up the pace although frames never arrive exactly then.
        val onTime = due?.takeIf { it.elapsedNow() < INTERVAL }
        nextDue = (onTime ?: timeSource.markNow()) + INTERVAL
        frames.trySend(picture())
    }

    override fun onHistogram(on: Boolean) = change { it.copy(histogram = on) }

    override fun onPeaking(on: Boolean) = change { it.copy(peaking = on) }

    override fun onZebra(on: Boolean) = change { it.copy(zebra = on) }

    private fun change(edit: (AppSettings) -> AppSettings) {
        context.scope.launch { context.settings.update(edit) }
    }

    /** How far a photo taken now must turn clockwise to be level, or null if it should stay as it is. */
    fun tiltForPhoto(): Float? {
        val (mode, lens) = context.camera
        if (!autoLevel || !mode.takesPhotos) return null
        val turned = gravity?.let(::phoneTurn) ?: return null
        // Photos are turned upright in quarter turns, so only the rest is left.
        val tilt = turned - (turned / 90).roundToInt() * 90
        // The front camera looks at the phone's turn from the other side, and its photos are not mirrored.
        return (if (lens?.facing == Facing.FRONT) -tilt else tilt).takeIf(::canStraighten)
    }

    override fun onGravity(gravity: Gravity?) {
        this.gravity = gravity
    }

    private companion object {
        val INTERVAL = 1.seconds / 15

        /** Up must lie at least this much in the plane of the screen, or the horizon is not clear. */
        const val UPRIGHT = 0.5f

        /** Degrees clockwise from the phone's natural position. Null if it points up or down too steeply. */
        fun phoneTurn(up: Gravity): Float? {
            val inPlane = hypot(up.x, up.y)
            if (inPlane < UPRIGHT * hypot(inPlane, up.z)) return null
            return -Math.toDegrees(atan2(up.x, up.y).toDouble()).toFloat()
        }

        fun look(frame: LumaFrame, aids: Aids) = AidState(
            histogram = if (aids.histogram) histogram(frame) else null,
            marks = if (aids.peaking || aids.zebra) mark(frame, aids) else null,
        )

        fun mark(frame: LumaFrame, aids: Aids): MarkedPicture {
            val size = frame.width * frame.height
            val pixels = IntArray(size)
            val marks = ByteArray(size)
            if (aids.zebra) {
                bright(frame, marks)
                for (i in pixels.indices) {
                    val striped = (i % frame.width + i / frame.width) % (2 * STRIPE) < STRIPE
                    if (striped && marks[i] == MARKED) pixels[i] = ZEBRA_COLOR
                }
            }
            if (aids.peaking) {
                edges(frame, marks)
                for (i in pixels.indices) if (marks[i] == MARKED) pixels[i] = PEAKING_COLOR
            }
            return MarkedPicture(frame.width, frame.height, pixels)
        }

        const val MARKED: Byte = 1

        /** In pixels of the live frame. */
        const val STRIPE = 4

        /** Hardly anything in front of a camera has this colour, and it shows on dark and light alike. */
        const val PEAKING_COLOR = 0xFFFF00FF.toInt()
        const val ZEBRA_COLOR = 0xC0000000.toInt()
    }
}
