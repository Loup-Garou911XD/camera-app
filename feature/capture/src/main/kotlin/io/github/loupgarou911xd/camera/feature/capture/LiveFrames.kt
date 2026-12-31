// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.feature.capture

import android.media.Image
import io.github.loupgarou911xd.camera.core.camera.CameraEngine
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.time.Duration
import kotlin.time.TimeMark
import kotlin.time.TimeSource
import kotlinx.coroutines.channels.Channel

/** Lets several parts look at the live picture, although the camera has room for only one analyzer. */
class LiveFrames(private val engine: CameraEngine, private val time: TimeSource) {
    private inner class Listener(val every: Duration) {
        val frames = Channel<LumaFrame>(capacity = 1)
        val isIdle = AtomicBoolean()

        /** Used only on the camera's thread. */
        private var nextDue: TimeMark? = null

        /** Whether the listener takes the frame that has just come. Not while it is busy or if the frame comes too soon. */
        fun takesNext(): Boolean {
            val due = nextDue
            if (due != null && !due.hasPassedNow()) return false
            if (!isIdle.compareAndSet(true, false)) return false
            // Counting from when the frame was due keeps up the pace although frames never arrive exactly then.
            val onTime = due?.takeIf { it.elapsedNow() < every }
            nextDue = (onTime ?: time.markNow()) + every
            return true
        }
    }

    private val listeners = CopyOnWriteArrayList<Listener>()
    private val onImage: (Image) -> Unit = { image -> offer { LumaFrame.copyOf(image) } }

    /**
     * Calls [onFrame] with a new frame at most once in [every], until cancelled. Frames that come while it is
     * still busy are left out. Others may look at the same frame at the same time.
     */
    suspend fun watch(every: Duration, onFrame: suspend (LumaFrame) -> Unit): Nothing {
        val listener = Listener(every)
        synchronized(listeners) {
            listeners += listener
            if (listeners.size == 1) engine.setAnalyzer(onImage)
        }
        try {
            while (true) {
                listener.isIdle.set(true)
                onFrame(listener.frames.receive())
            }
        } finally {
            synchronized(listeners) {
                listeners -= listener
                if (listeners.isEmpty()) engine.removeAnalyzer(onImage)
            }
        }
    }

    /** Called on the camera's thread, so it only copies the picture, and only if somebody wants it. */
    internal fun offer(picture: () -> LumaFrame) {
        val due = listeners.filter { it.takesNext() }
        if (due.isEmpty()) return
        val frame = picture()
        for (listener in due) listener.frames.trySend(frame)
    }
}
