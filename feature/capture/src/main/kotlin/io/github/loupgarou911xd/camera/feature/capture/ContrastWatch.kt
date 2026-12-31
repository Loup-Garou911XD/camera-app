// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.feature.capture

import io.github.loupgarou911xd.camera.core.camera.CaptureMode
import io.github.loupgarou911xd.camera.core.camera.EngineState
import io.github.loupgarou911xd.camera.core.camera.FlashMode
import io.github.loupgarou911xd.camera.core.camera.LensId
import io.github.loupgarou911xd.camera.core.settings.MergeChoice
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Whether photos can be merged of several shots here. */
internal val CameraSetup.canMerge
    get() = mode == CaptureMode.PHOTO && lens?.canMerge == true && !isForOtherApp

/** Shots for merging are all alike, so light that the user asked for would have to stay on for all of them. */
internal val CameraSetup.hasOwnLight
    get() = controls.flash == FlashMode.ON || controls.flash == FlashMode.TORCH

/** Whether the next photo could be an HDR photo, so that the contrast matters. */
internal val MergeChoice.mayBeHdr get() = this == MergeChoice.AUTO || this == MergeChoice.HDR

/** Tells from the live picture whether the scene has strong contrast. */
internal class ContrastWatch(private val context: ShotContext, private val time: TimeSource) {
    private data class Watched(val lens: LensId, val isOpen: Boolean)

    internal var background: CoroutineDispatcher = Dispatchers.Default

    private val _isStrong = MutableStateFlow(false)

    /** Strong contrast has lasted for a while. */
    val isStrong: StateFlow<Boolean> = _isStrong.asStateFlow()

    /** What was seen last through this lens. */
    var newest: Contrast? = null
        private set

    private var seenThrough: LensId? = null
    private var changedAt: TimeMark? = null

    /** Lenses without live pictures once the camera is set up for merging. The end of HDR could not be seen. */
    private val blind = mutableSetOf<LensId>()

    init {
        context.scope.launch {
            combine(context.cameras, context.settings.settings) { camera, settings ->
                val applies = settings.merge.mayBeHdr && camera.canMerge && !camera.hasOwnLight
                camera.lens?.takeIf { applies }?.let { Watched(it.id, camera.isOpen) }
            }.distinctUntilChanged().collectLatest { follow(it) }
        }
    }

    private suspend fun follow(watched: Watched?) {
        if (watched?.lens != seenThrough) newest = null
        seenThrough = watched?.lens
        if (watched == null || watched.lens in blind) {
            newest = null
            _isStrong.value = false
            return
        }
        // The camera restarts when the answer changes, so the answer must outlast that.
        if (!watched.isOpen) return
        coroutineScope {
            launch { noticeBlindness(watched.lens) }
            var differsSince: TimeMark? = null
            context.liveFrames.watch(PACE) { frame ->
                val seen = withContext(background) { contrast(frame) }
                newest = seen
                val since = differsSince ?: time.markNow()
                differsSince = since.takeIf { HdrPlanner.isStrong(seen, isStrong.value) != isStrong.value }
                val waits = changedAt?.let { it.elapsedNow() < PAUSE } == true
                if (differsSince == null || since.elapsedNow() < STEADY || waits) return@watch
                differsSince = null
                changedAt = time.markNow()
                _isStrong.value = !isStrong.value
            }
        }
    }

    private suspend fun noticeBlindness(lens: LensId) {
        combine(context.engine.state, context.engine.liveFrames, isStrong) { engine, live, strong ->
            strong && engine == EngineState.Previewing && !live
        }.distinctUntilChanged().collectLatest { isBlind ->
            if (!isBlind) return@collectLatest
            // While the camera restarts, this can be so for a moment.
            delay(SETTLED)
            blind += lens
            newest = null
            _isStrong.value = false
        }
    }

    private companion object {
        val PACE = 500.milliseconds
        val STEADY = 1.seconds

        /** Each change restarts the camera. */
        val PAUSE = 5.seconds
        val SETTLED = 500.milliseconds
    }
}
