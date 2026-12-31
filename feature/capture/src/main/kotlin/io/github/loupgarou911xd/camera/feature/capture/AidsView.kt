// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.feature.capture

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

/** Opens the list of aids. Sits in the top row in photo modes. */
@Suppress("UNUSED_PARAMETER")
@Composable
internal fun AidsButton(state: CaptureUiState, actions: AidActions) = Unit

/** Covers exactly the preview. */
@Suppress("UNUSED_PARAMETER")
@Composable
internal fun AidsOverlay(state: CaptureUiState, displayDegrees: Int, modifier: Modifier = Modifier) = Unit

/** Sensors that the aids listen to while the screen is shown. */
@Suppress("UNUSED_PARAMETER")
@Composable
internal fun AidsEffects(state: CaptureUiState, actions: AidActions) = Unit
