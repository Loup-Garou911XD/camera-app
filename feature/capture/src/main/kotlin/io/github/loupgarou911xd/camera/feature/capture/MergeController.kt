// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.feature.capture

import io.github.loupgarou911xd.camera.core.camera.CameraReadings
import io.github.loupgarou911xd.camera.core.camera.CapturedFrame
import io.github.loupgarou911xd.camera.core.camera.EngineException
import io.github.loupgarou911xd.camera.core.camera.LensCapabilities
import io.github.loupgarou911xd.camera.core.camera.ManualControls
import io.github.loupgarou911xd.camera.core.camera.ManualExposure
import io.github.loupgarou911xd.camera.core.camera.StillRequest
import io.github.loupgarou911xd.camera.core.camera.WhiteBalance
import io.github.loupgarou911xd.camera.core.media.PhotoJob
import io.github.loupgarou911xd.camera.core.settings.AppSettings
import io.github.loupgarou911xd.camera.core.settings.MergeChoice
import java.time.Instant
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.nanoseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.DurationUnit
import kotlin.time.TimeMark
import kotlin.time.TimeSource
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** What a photo merged of several shots is made for. */
enum class MergeKind { NIGHT, HDR }

data class MergeState(
    /** Whether this camera can do it in this mode. */
    val isOffered: Boolean = false,
    /** What the next photo will be, or null for an ordinary one. */
    val next: MergeKind? = null,
    /** From 0 to 1 while the shots are taken, or null. */
    val progress: Float? = null,
    /** How long the next photo will take if it is a night photo of a second or more. */
    val seconds: Int? = null,
) {
    val isActive get() = next != null
    val isRunning get() = progress != null
}

interface MergeActions {
    fun onMerge(choice: MergeChoice) = Unit

    /** Turning speeds in radians per second. */
    fun onGyroscope(x: Float, y: Float, z: Float, timeNs: Long) = Unit
}

class MergeController internal constructor(
    private val context: ShotContext,
    private val merge: ShotMerge,
    private val time: TimeSource,
) : MergeActions {
    internal val contrast = ContrastWatch(context, time)

    /** The light has been low for a while. */
    private val isDark = MutableStateFlow(false)
    private val running = MutableStateFlow<Running?>(null)

    /** Whether the phone lies still, for the expected time. */
    private val isLying = MutableStateFlow(false)
    private val steadiness = Steadiness()
    private var turnedAt: TimeMark? = null
    private var newestTurn = 0L
    private var ending: CompletableDeferred<Unit>? = null
    private var hasShots = false

    /** What is seen of a photo while its shots are taken. */
    private data class Running(val progress: Float, val seconds: Int?)

    /** How long a night photo would take now. */
    private val expected =
        combine(context.cameras, context.engine.readings, isLying, merge.shotTime) { camera, readings, isStill, shotTime ->
            val lens = camera.lens
            if (readings == null || lens == null) null else nightShots(readings, isStill, lens)?.seconds(shotTime)
        }.distinctUntilChanged()

    private val offered =
        combine(context.cameras, context.settings.settings, isDark, contrast.isStrong) { camera, settings, dark, strong ->
            MergeState(camera.canMerge, next(camera, settings, dark, strong))
        }

    val state: StateFlow<MergeState> = combine(offered, expected, running) { offered, expected, running ->
        val seconds = if (running == null) expected else running.seconds
        offered.copy(progress = running?.progress, seconds = seconds.takeIf { offered.next == MergeKind.NIGHT })
    }.stateIn(context.scope, SharingStarted.Eagerly, MergeState())

    init {
        context.scope.launch {
            // Flickering light must not switch it back and forth, because each time the camera restarts.
            combine(context.engine.readings.filterNotNull(), isDark, NightPlanner::isDark).distinctUntilChanged()
                .collectLatest { dark ->
                    if (dark == isDark.value) return@collectLatest
                    delay(STEADY_MS)
                    isDark.value = dark
                }
        }
        context.scope.launch {
            isLying.collectLatest {
                // Nobody says so when the gyroscope falls silent.
                while (isStill) delay(SILENCE)
                isLying.value = false
            }
        }
    }

    private fun next(camera: CameraSetup, settings: AppSettings, dark: Boolean, strong: Boolean): MergeKind? {
        if (!camera.canMerge || camera.hasOwnLight) return null
        return when (settings.merge) {
            MergeChoice.AUTO -> if (dark) MergeKind.NIGHT else MergeKind.HDR.takeIf { strong }
            MergeChoice.NIGHT -> MergeKind.NIGHT
            MergeChoice.HDR -> MergeKind.HDR
            MergeChoice.OFF -> null
        }
    }

    /** Whether the camera should deliver photos for merging. Unlike [state], this is never behind. */
    fun wantsMerging(settings: AppSettings) = next(settings) != null

    private fun next(settings: AppSettings) = next(context.camera, settings, isDark.value, contrast.isStrong.value)

    /** What the shutter takes now, or null for an ordinary photo, also if the camera could not be set up for merging. */
    fun kindNow(settings: AppSettings): MergeKind? = next(settings).takeIf { context.engine.uncompressed.value }

    override fun onMerge(choice: MergeChoice) {
        context.scope.launch { context.settings.update { it.copy(merge = choice) } }
    }

    override fun onGyroscope(x: Float, y: Float, z: Float, timeNs: Long) {
        steadiness.add(x, y, z, timeNs)
        newestTurn = timeNs
        turnedAt = time.markNow()
        isLying.value = isStill
        if (hasShots && sqrt(x * x + y * y + z * z) > SWUNG_AWAY) stop()
    }

    private val isStill get() = turnedAt?.let { it.elapsedNow() < SILENCE } == true && steadiness.isStill(newestTurn)

    /** Ends the shots. Does nothing if none are being taken. */
    fun stop() {
        ending?.complete(Unit)
    }

    /** Takes one photo, whatever happens. It is never cancelled: [stop] ends it early. */
    suspend fun run(kind: MergeKind) {
        running.value = Running(0f, state.value.seconds)
        try {
            if (!takeShots(kind)) context.shoot()
        } finally {
            hasShots = false
            ending = null
            running.value = null
        }
    }

    /** The [shots] are all alike and end after [limit] at the latest. */
    private class Shots(
        val exposure: ManualExposure,
        val shots: Int,
        val limit: Duration,
        val look: Look,
        /** In the hand the shots are short, and people are solid in them. */
        val majority: Boolean = false,
    ) {
        val shutter get() = exposure.shutterNs.nanoseconds

        /** How long they will take if each needs [shotTime] to be merged, or null if that is hardly worth telling. */
        fun seconds(shotTime: Duration?): Int? =
            minOf(maxOf(shutter, shotTime ?: Duration.ZERO) * shots, limit).toDouble(DurationUnit.SECONDS).roundToInt().takeIf { it >= 1 }
    }

    private fun nightShots(readings: CameraReadings, isStill: Boolean, lens: LensCapabilities): Shots? {
        val plan = NightPlanner.plan(readings, isStill, lens) ?: return null
        val limit = if (isStill) STILL_LIMIT else HELD_LIMIT
        return Shots(plan.exposure, plan.shots, limit, Look.Night(plan.gain, plan.mostGain), majority = isStill)
    }

    private fun hdrShots(readings: CameraReadings, lens: LensCapabilities): Shots? {
        val plan = HdrPlanner.plan(readings, contrast.newest?.blown, lens) ?: return null
        return Shots(plan.exposure, plan.shots, HDR_LIMIT, Look.Hdr(plan.stops))
    }

    /** Returns false if an ordinary photo has to do. */
    private suspend fun takeShots(kind: MergeKind): Boolean {
        val pressed = Instant.now()
        val lens = context.camera.lens ?: return false
        // From here on, it can be stopped.
        val ending = CompletableDeferred<Unit>().also { ending = it }
        val readings = try {
            context.engine.settle()
        } catch (_: EngineException) {
            null
        } ?: return false
        val plan = when (kind) {
            MergeKind.NIGHT -> nightShots(readings, isStill, lens)
            MergeKind.HDR -> hdrShots(readings, lens)
        } ?: return false
        val fixed = ManualControls(plan.exposure, readings.focusDioptres, WhiteBalance.Locked)
        val request = StillRequest(context.deviceRotation, fixed, plain = true)
        val tilt = context.tiltForPhoto()
        val seconds = if (kind == MergeKind.NIGHT) plan.seconds(merge.shotTime.value) else null
        running.value = Running(0f, seconds)
        val stack = merge.begin(plan.majority)
        val adding = Mutex()
        val firstShot = CompletableDeferred<Unit>()
        var description: PhotoJob? = null
        var exposureNs = 0L
        var lacksMemory = false
        var firstAt: TimeMark? = null
        var shotTime: Duration? = null
        var isAtLimit = false

        suspend fun add(frame: CapturedFrame) {
            if (description == null) description = context.jobFor(frame)
            val exposure = frame.exposureNs ?: plan.exposure.shutterNs
            stack.add(frame)
            exposureNs += exposure
            hasShots = stack.shots > 0
            running.value = Running(stack.shots.toFloat() / plan.shots, seconds)
            val first = firstAt ?: time.markNow().also { firstAt = it }
            if (stack.shots > 1) shotTime = first.elapsedNow() / (stack.shots - 1)
        }

        coroutineScope {
            launch {
                // Getting ready takes time too, but nothing is seen while it does.
                if (withTimeoutOrNull(FIRST_SHOT + plan.shutter) { firstShot.await() } != null) delay(plan.limit)
                // Set first, because whoever waits for the end may go on before complete returns.
                isAtLimit = !ending.isCompleted
                ending.complete(Unit)
            }
            launch {
                context.host.heat.first { it == Heat.CRITICAL }
                ending.complete(Unit)
            }
            launch {
                try {
                    context.engine.captureContinuously(request).collect { frame ->
                        firstShot.complete(Unit)
                        withContext(NonCancellable) { adding.withLock { add(frame) } }
                        if (stack.shots < plan.shots) return@collect
                        ending.complete(Unit)
                        awaitCancellation()
                    }
                } catch (_: EngineException) {
                    ending.complete(Unit)
                } catch (_: OutOfMemoryError) {
                    lacksMemory = true
                    ending.complete(Unit)
                }
            }
            ending.await()
            // The photo is safe before the camera has given up the last exposure, which can take a while.
            adding.withLock {
                val job = description
                if (stack.shots == 0 || job == null || lacksMemory) {
                    stack.discard()
                } else {
                    val metadata = job.metadata?.copy(exposureNs = exposureNs, takenAt = pressed)
                    save(job.copy(source = stack.picture(plan.look), metadata = metadata, tilt = tilt))
                    // The first shots are only collected, so a photo that was stopped early tells nothing.
                    if (kind == MergeKind.NIGHT && (isAtLimit || stack.shots >= plan.shots)) shotTime?.let { learn(it, plan.shutter) }
                }
            }
            coroutineContext.cancelChildren()
        }
        if (lacksMemory) {
            if (context.shoot()) context.report(CaptureMessage.Note(R.string.merge_no_memory))
            return true
        }
        return hasShots
    }

    /** A long exposure hides how long merging takes, which was not longer than the whole shot. */
    private fun learn(shotTime: Duration, shutter: Duration) {
        merge.shotTime.update { if (shotTime > shutter * SLOWER) shotTime else it?.coerceAtMost(shotTime) }
    }

    /** Started at once and never cancelled, so that the photo is saved even if this screen goes away. */
    private fun save(job: PhotoJob) {
        context.scope.launch(start = CoroutineStart.UNDISPATCHED) {
            withContext(NonCancellable) { context.save(job) }
        }
    }

    private companion object {
        const val STEADY_MS = 1_000L
        val HELD_LIMIT = 6.seconds
        val STILL_LIMIT = 10.seconds
        val HDR_LIMIT = 2.seconds

        /** Without a shot so long after its exposure could be over, an ordinary photo has to do. */
        val FIRST_SHOT = 4.seconds
        val SILENCE = 200.milliseconds

        /** So many times the shutter time, and the shots waited for something else. */
        const val SLOWER = 1.25

        /** Radians per second. Nobody holds a phone still while it turns this fast. */
        const val SWUNG_AWAY = 1f
    }
}
