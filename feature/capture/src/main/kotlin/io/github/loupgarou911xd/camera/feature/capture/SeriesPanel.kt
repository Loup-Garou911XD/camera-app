// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.feature.capture

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

/** Setup and progress of a series. Shown only in Pro mode. */
@Suppress("UNUSED_PARAMETER")
@Composable
internal fun SeriesPanel(state: CaptureUiState, actions: SeriesActions, modifier: Modifier = Modifier) = Unit

/** What a running series needs from the screen, such as dimming it. */
@Suppress("UNUSED_PARAMETER")
@Composable
internal fun SeriesEffects(state: CaptureUiState, actions: SeriesActions) = Unit
