// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.feature.capture

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import io.github.loupgarou911xd.camera.core.camera.CameraEngine
import io.github.loupgarou911xd.camera.core.camera.CaptureMode
import io.github.loupgarou911xd.camera.core.camera.EngineState
import io.github.loupgarou911xd.camera.core.camera.Facing
import io.github.loupgarou911xd.camera.core.camera.LensCapabilities
import io.github.loupgarou911xd.camera.core.camera.PreviewTarget
import io.github.loupgarou911xd.camera.core.camera.SessionConfig
import io.github.loupgarou911xd.camera.core.settings.PixelSize
import io.github.loupgarou911xd.camera.core.settings.StillFormat
import javax.inject.Inject
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class CaptureUiState(
    val engine: EngineState = EngineState.Closed,
    val previewSize: PixelSize? = null,
    val lens: LensCapabilities? = null,
)

@HiltViewModel
class CaptureViewModel @Inject constructor(private val engine: CameraEngine) : ViewModel() {
    private val lens = MutableStateFlow<LensCapabilities?>(null)
    private var opening: Job? = null
    private var closing: Job? = null

    val state: StateFlow<CaptureUiState> = combine(engine.state, engine.previewSize, lens, ::CaptureUiState)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), CaptureUiState())

    fun onStart() {
        val previousClose = closing
        opening?.cancel()
        opening = viewModelScope.launch {
            // A late close must not shut the camera that is about to open.
            previousClose?.join()
            val all = engine.lenses.first { it.isNotEmpty() }
            val main = all.firstOrNull { it.facing == Facing.BACK } ?: all.first()
            lens.value = main
            engine.open(SessionConfig(main.id, CaptureMode.PHOTO, StillFormat.JPEG, video = null))
        }
    }

    fun onStop() {
        opening?.cancel()
        closing = viewModelScope.launch { engine.close() }
    }

    fun onRetry() = onStart()

    fun onPreviewTarget(target: PreviewTarget?) = engine.attachPreview(target)
}
