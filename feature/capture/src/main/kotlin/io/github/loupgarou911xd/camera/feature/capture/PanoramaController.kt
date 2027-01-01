// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.feature.capture

import androidx.annotation.StringRes
import io.github.loupgarou911xd.camera.core.camera.CameraReadings
import io.github.loupgarou911xd.camera.core.camera.CapturedFrame
import io.github.loupgarou911xd.camera.core.camera.EngineException
import io.github.loupgarou911xd.camera.core.camera.EngineState
import io.github.loupgarou911xd.camera.core.camera.LensCapabilities
import io.github.loupgarou911xd.camera.core.camera.ManualControls
import io.github.loupgarou911xd.camera.core.camera.StillRequest
import io.github.loupgarou911xd.camera.core.camera.WhiteBalance
import io.github.loupgarou911xd.camera.core.camera.focalPixels
import io.github.loupgarou911xd.camera.core.imaging.Attitude
import io.github.loupgarou911xd.camera.core.imaging.Cylinder
import io.github.loupgarou911xd.camera.core.imaging.Strip
import io.github.loupgarou911xd.camera.core.media.PhotoJob
import io.github.loupgarou911xd.camera.core.media.PhotoSource
import java.time.Instant
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.nanoseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

data class PanoramaState(
    /** Whether this phone and lens can do it, in whichever mode the camera is. */
    val isOffered: Boolean = false,
    /** From the press until the camera may be restarted. */
    val isRunning: Boolean = false,
    /** From the moment the turn is to end, for whatever reason, until it is over. */
    val isEnding: Boolean = false,
    /** What to do now, or null as long as focus and exposure come to rest. */
    val advice: Advice? = null,
    /** What has been joined so far. */
    val strip: Strip? = null,
    /** There will be no panorama. An ordinary photo is taken instead. */
    val isOrdinary: Boolean = false,
    /** The last panorama is being saved, and the next one has to wait until then. */
    val isSaving: Boolean = false,
)

interface PanoramaActions {
    /** Ends the turn and keeps what there is, like another press on the shutter. */
    fun onEnd() = Unit
}

/** Takes the photos of a turn, joins them while they arrive, and saves the result. */
class PanoramaController internal constructor(
    private val context: ShotContext,
    private val join: ShotJoin,
) : PanoramaActions {
    private data class Shown(
        val isRunning: Boolean = false,
        val isEnding: Boolean = false,
        val advice: Advice? = null,
        val strip: Strip? = null,
        val isOrdinary: Boolean = false,
    )

    private val shown = MutableStateFlow(Shown())
    private val isSaving = MutableStateFlow(false)
    private var turn: Turn? = null

    val state: StateFlow<PanoramaState> = combine(context.cameras, shown, isSaving) { camera, shown, isSaving ->
        val isOffered = camera.lens?.canTurn == true && !camera.isForOtherApp && context.host.turning != null
        PanoramaState(isOffered, shown.isRunning, shown.isEnding, shown.advice, shown.strip, shown.isOrdinary, isSaving)
    }.stateIn(context.scope, SharingStarted.Eagerly, PanoramaState())

    /** Unlike [state], this is never behind. */
    val isRunning get() = shown.value.isRunning

    override fun onEnd() = stop()

    /** Ends the turn. Does nothing if there is none. */
    fun stop() {
        turn?.end()
    }

    /** Takes one panorama, or an ordinary photo if that has to do. It is never cancelled: [stop] ends it early. */
    suspend fun run() {
        shown.value = Shown(isRunning = true)
        try {
            val turn = newTurn()
            this.turn = turn
            if (turn != null && turn.take()) return
            shown.value = Shown(isRunning = true, isEnding = true, isOrdinary = true)
            // It says itself if it fails.
            if (context.shoot()) (if (turn != null) turn.whyNone else R.string.panorama_not_started)?.let(::tell)
        } finally {
            turn = null
            shown.value = Shown()
        }
    }

    /** Null if the camera or the phone cannot do it now. */
    private fun newTurn(): Turn? {
        val lens = context.camera.lens ?: return null
        val size = lens.turnSize ?: return null
        val turning = context.host.turning ?: return null
        if (!context.engine.uncompressed.value) return null
        return Turn(lens, LensView(lens.focalPixels(size), size.width, size.height), turning)
    }

    private fun tell(@StringRes note: Int) = context.report(CaptureMessage.Note(note))

    /** Null if the camera cannot be held at what it uses now. */
    private fun fixed(readings: CameraReadings, lens: LensCapabilities): ManualControls? {
        if (!lens.manualSensor) return ManualControls(lock = true)
        val exposure = TurnPlanner.exposure(readings, lens)
        val focus = readings.focusDioptres
        // The camera holds what it does not tell.
        val needsLock = exposure == null || focus == null && lens.closestFocusDioptres > 0
        if (needsLock && !lens.canLockExposure) return null
        return ManualControls(exposure, focus, WhiteBalance.Locked, needsLock)
    }

    /** Started at once and never cancelled, so that the photo is saved even if this screen goes away. */
    private fun save(job: PhotoJob) {
        context.scope.launch(start = CoroutineStart.UNDISPATCHED) {
            withContext(NonCancellable) {
                // Nothing waits for an ordinary photo, and the next panorama waits for the last.
                val isPanorama = job.source is PhotoSource.Made
                if (isPanorama) isSaving.value = true
                try {
                    context.save(job)
                } finally {
                    if (isPanorama) isSaving.value = false
                }
            }
        }
    }

    /** Taken while the phone was held at [attitude]. */
    private class Shot(val frame: CapturedFrame, val attitude: Attitude)

    /** How the phone was held during the last seconds. It is kept in memory only. */
    private class Motion {
        private val past = ArrayDeque<Turned>()
        val newest = MutableStateFlow<Turned?>(null)

        fun add(turned: Turned) {
            past.addLast(turned)
            while (past.first().timeNs < turned.timeNs - KEPT_NS) past.removeFirst()
            newest.value = turned
        }

        /** Photos can be a little ahead of the sensors, so it waits for the next value, but not for ever. */
        suspend fun at(timeNs: Long): Attitude? {
            withTimeoutOrNull(AHEAD) { newest.first { it != null && it.timeNs >= timeNs } }
            return past.minByOrNull { abs(it.timeNs - timeNs) }?.attitude
        }
    }

    /** One turn. Everything here runs on the thread of the screen, except for the joining itself. */
    private inner class Turn(
        private val lens: LensCapabilities,
        private val view: LensView,
        private val turning: Flow<Turned>,
    ) {
        private val pressed = Instant.now()
        private val motion = Motion()
        private val ending = CompletableDeferred<Unit>()

        /** Why it ended, if the user should know. */
        @StringRes
        private var note: Int? = null

        /** So many photos may be in memory, the one that is being taken included. */
        private val room = Semaphore(MOST_OPEN)
        private val arrived = Channel<Shot>(Channel.UNLIMITED)

        /** Set once the camera is held. */
        private var request: StillRequest? = null
        private var shutterNs = 0L
        private var guide: TurnGuide? = null
        private var taking: Job? = null

        /** How many were asked for and have not been lost. */
        private var photos = 0

        /** Kept until there is a panorama of at least two, because until then it is the photo to save. */
        private var first: Shot? = null
        private var description: Deferred<PhotoJob>? = null
        private var tilt: Float? = null

        private var joining: Joining? = null
        private var joined = 0
        private var isHalved = false
        private var takesMore = true

        /** Why there was not even one photo, if the user should know. */
        val whyNone get() = if (note == R.string.panorama_interrupted) R.string.panorama_not_started else note

        fun end(@StringRes note: Int? = null) {
            if (!ending.complete(Unit)) return
            this.note = note
            shown.update { it.copy(isEnding = true, isOrdinary = photos == 0) }
        }

        /** Returns false if there was not even one photo. */
        suspend fun take(): Boolean {
            try {
                coroutineScope {
                    val watching = launch { watch(this@coroutineScope) }
                    if (hold()) {
                        val silence = launch { endInSilence() }
                        val adding = launch { for (shot in arrived) add(shot) }
                        ending.await()
                        // A photo that is on its way still counts.
                        taking?.join()
                        context.hold(null)
                        arrived.close()
                        adding.join()
                        silence.cancel()
                    }
                    watching.cancel()
                }
                return save()
            } finally {
                context.hold(null)
                while (true) (arrived.tryReceive().getOrNull() ?: break).frame.close()
                first?.frame?.close()
                joining?.discard()
            }
        }

        private suspend fun watch(photos: CoroutineScope) = coroutineScope {
            launch { turning.collect { on(it, photos) } }
            launch {
                context.host.heat.first { it == Heat.CRITICAL }
                end(R.string.panorama_interrupted)
            }
            launch {
                context.cameras.first { !it.isOpen || it.lens != lens }
                end()
            }
            launch {
                context.engine.state.first { it != EngineState.Previewing }
                end()
            }
        }

        /** Lets the camera come to rest and holds it there. Returns false if there can be no turn. */
        private suspend fun hold(): Boolean {
            val readings = try {
                context.engine.settle() ?: CameraReadings(null, null, null)
            } catch (_: EngineException) {
                end(R.string.panorama_not_started)
                return false
            }
            val fixed = fixed(readings, lens)
            if (fixed == null) {
                end(R.string.panorama_not_started)
                return false
            }
            if (ending.isCompleted) return false
            joining = join.begin(view)
            shutterNs = fixed.exposure?.shutterNs ?: readings.shutterNs ?: USUAL_SHUTTER_NS
            context.hold(fixed)
            request = StillRequest(context.deviceRotation, fixed)
            return true
        }

        /** The guide ends a turn only when it hears from the sensors. */
        private suspend fun endInSilence() {
            motion.newest.collectLatest {
                delay(SILENCE)
                end(R.string.panorama_interrupted)
            }
        }

        private fun on(turned: Turned, photos: CoroutineScope) {
            motion.add(turned)
            val request = request
            if (request == null || ending.isCompleted) return
            // Nothing can be sized for a phone that looks almost straight up or down.
            if (guide == null && abs(turned.attitude.pitch) > STEEPEST) return end(R.string.panorama_too_steep)
            val guide = guide ?: guideFor(turned.attitude).also { guide = it }
            val advice = guide.on(turned.attitude, turned.timeNs)
            shown.update { it.copy(advice = advice) }
            if (advice.takesPhoto) taking = photos.launch { takePhoto(guide, request) }
            if (advice.end != null) end(if (advice.end == End.TOO_FAST) R.string.panorama_too_fast else null)
        }

        private fun guideFor(held: Attitude): TurnGuide {
            val across = held.leaned(lens.sensorOrientation.toFloat()).matrix
            val isWidthUpright = abs(across[3]) > abs(across[4])
            val width = if (isWidthUpright) view.height else view.width
            val degrees = Math.toDegrees(2 * atan(width / 2.0 / view.focalPixels)).toFloat()
            val cylinder = Cylinder.sizeFor(
                view.focalPixels, view.width, view.height, isUpright = isWidthUpright == (view.width >= view.height),
                JoinedShots.MOST_PIXELS, held.pitch,
            )
            return TurnGuide(degrees, TurnPlanner.fastest(shutterNs, (cylinder.pixelsPerRadian * PI / 180).toFloat()))
        }

        private suspend fun takePhoto(guide: TurnGuide, request: StillRequest) {
            room.acquire()
            // It may have ended while there was no room.
            if (ending.isCompleted) return room.release()
            photos++
            val askedAt = motion.newest.value
            if (description == null) tilt = context.tiltForPhoto()
            var frame: CapturedFrame? = null
            try {
                // Whatever comes too late is closed by the engine.
                withTimeoutOrNull(LONGEST_WAIT + shutterNs.nanoseconds) { frame = context.engine.capture(request) }
            } catch (_: EngineException) {
                // Handled like one that did not come in time.
            }
            val photo = frame
            if (photo == null) {
                photos--
                room.release()
                return end(R.string.panorama_interrupted)
            }
            val started = photo.startedNs?.takeIf { lens.hasSensorClock }
            val attitude = started?.let { motion.at(it + (photo.exposureNs ?: shutterNs) / 2) } ?: askedAt?.attitude
            // If it does not count, the guide ends the turn.
            if (attitude == null || !guide.took(attitude)) {
                photos--
                photo.close()
                return room.release()
            }
            arrived.trySend(Shot(photo, attitude.leaned(lens.sensorOrientation.toFloat())))
        }

        private suspend fun add(shot: Shot) = coroutineScope {
            val isFirst = first == null && joined == 0
            if (isFirst) {
                first = shot
                description = async { context.jobFor(shot.frame) }
            }
            if (takesMore && fits(shot)) {
                joined++
                shown.update { it.copy(strip = joining?.strip()) }
            } else {
                takesMore = false
            }
            if (!isFirst) release(shot)
            if (joined > 1) {
                // The description still reads from the frame.
                description?.await()
                first?.let(::release)
                first = null
            }
        }

        private fun release(shot: Shot) {
            shot.frame.close()
            room.release()
        }

        private suspend fun fits(shot: Shot): Boolean {
            val joining = joining ?: return false
            try {
                if (joining.add(shot.frame, shot.attitude)) return true
                end(
                    when {
                        // Only the pitch can be wrong with the first one.
                        joined == 0 -> R.string.panorama_too_steep
                        // Beyond 180 degrees nothing fits, which is as it should be.
                        joining.degrees >= NEARLY_ALL -> null
                        else -> R.string.panorama_does_not_fit
                    },
                )
                return false
            } catch (_: OutOfMemoryError) {
                if (joined > 1) {
                    end(R.string.panorama_interrupted)
                    return false
                }
            }
            return fitsHalved(shot)
        }

        /** Begins again at half the size, once, as long as all photos are still there. */
        private suspend fun fitsHalved(shot: Shot): Boolean {
            joining?.discard()
            joining = null
            if (isHalved) return lackMemory()
            isHalved = true
            try {
                val halved = join.begin(view.halved()).also { joining = it }
                val before = first?.takeIf { it !== shot }
                if ((before == null || halved.add(before.frame, before.attitude)) && halved.add(shot.frame, shot.attitude)) return true
                end(if (joined == 0) R.string.panorama_too_steep else R.string.panorama_does_not_fit)
            } catch (_: OutOfMemoryError) {
                return lackMemory()
            }
            return false
        }

        private fun lackMemory(): Boolean {
            end()
            // Even if it had ended already, this is why the photo is no panorama.
            note = R.string.panorama_no_memory
            return false
        }

        private suspend fun save(): Boolean {
            val job = description?.await() ?: return false
            val metadata = job.metadata?.copy(takenAt = pressed)
            val joining = joining
            if (joined > 1 && joining != null) {
                // From here on it belongs to the job.
                this.joining = null
                save(job.copy(source = joining.picture(isHalved), rotation = 0, mirrored = false, metadata = metadata))
            } else {
                first = null
                save(job.copy(metadata = metadata, tilt = tilt))
            }
            note?.let(::tell)
            return true
        }
    }

    private companion object {
        const val MOST_OPEN = 2

        /** Enough for the longest wait for a photo. */
        const val KEPT_NS = 10_000_000_000L
        val LONGEST_WAIT = 6.seconds
        val AHEAD = 200.milliseconds
        val SILENCE = 2.seconds

        /** For cameras that do not tell theirs. */
        const val USUAL_SHUTTER_NS = 16_666_667L

        /** In degrees up or down. A photo that looks further away from the horizon cannot be joined. */
        const val STEEPEST = 45f

        /** In degrees. */
        const val NEARLY_ALL = 175f
    }
}
