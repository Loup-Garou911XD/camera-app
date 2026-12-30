// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.feature.scan

import android.media.Image
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import io.github.loupgarou911xd.camera.core.camera.CameraEngine
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Reads codes from the camera while it is in scan mode. Results stay in memory only. */
@HiltViewModel
class ScanViewModel @Inject constructor(private val engine: CameraEngine) : ViewModel() {
    private val analyzer by lazy { BarcodeAnalyzer() }
    internal var decode: (Luma) -> String? = { analyzer.decode(it) }
    internal var background: CoroutineDispatcher = Dispatchers.Default
    internal var timeSource: TimeSource = TimeSource.Monotonic

    private val _result = MutableStateFlow<ScanContent?>(null)
    val result: StateFlow<ScanContent?> = _result.asStateFlow()

    private val reading = AtomicBoolean()
    private var closed: String? = null
    private var closedSeen: TimeMark? = null

    private val onImage: (Image) -> Unit = { image -> offer { Luma.copyOf(image) } }

    fun onStart() = engine.setAnalyzer(onImage)

    fun onStop() = engine.removeAnalyzer(onImage)

    /** Called on the camera's thread, so it only copies the picture. Skips it while still busy with another. */
    internal fun offer(picture: () -> Luma) {
        if (_result.value != null || !reading.compareAndSet(false, true)) return
        val luma = picture()
        viewModelScope.launch {
            try {
                withContext(background) { decode(luma) }?.let(::found)
            } finally {
                reading.set(false)
            }
        }
    }

    private fun found(raw: String) {
        val stillInView = raw == closed && closedSeen?.let { it.elapsedNow() < LOOK_AWAY } == true
        if (stillInView) {
            closedSeen = timeSource.markNow()
        } else {
            _result.value = ScanContent.parse(raw)
        }
    }

    /** The same code does not open again until the camera has looked away from it. */
    fun onClose() {
        closed = _result.value?.raw ?: return
        closedSeen = timeSource.markNow()
        _result.value = null
    }

    private companion object {
        val LOOK_AWAY = 2.seconds
    }
}
