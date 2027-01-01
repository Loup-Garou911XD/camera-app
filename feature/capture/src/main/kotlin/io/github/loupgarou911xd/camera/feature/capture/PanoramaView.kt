// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.feature.capture

import android.graphics.Bitmap
import androidx.annotation.StringRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleStartEffect
import io.github.loupgarou911xd.camera.core.imaging.Strip
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Says what to do and shows how far the turn has come. The words are always the same two texts, because only a change
 * of a text that is there already is spoken. If the screen does not turn with the phone, [phoneDegrees] tells how the
 * phone is held, clockwise.
 */
@Composable
internal fun PanoramaGuide(
    state: PanoramaState,
    displayDegrees: Int,
    phoneDegrees: Int?,
    modifier: Modifier = Modifier,
    /** Keeps its place and its words, but draws nothing. */
    isHidden: Boolean = false,
    gravity: () -> Offset? = rememberGravity(),
) {
    // How far the screen is turned clockwise against the world.
    val askew = if (phoneDegrees == null) 0 else phoneDegrees + displayDegrees
    val advice = state.advice
    // Only a text that does not fit scrolls, since the preview gets no gestures where something scrolls.
    var isTooHigh by remember { mutableStateOf(false) }
    val scroll = rememberScrollState()
    LaunchedEffect(scroll.maxValue) { if (scroll.maxValue == 0) isTooHigh = false }
    val scrolls = isTooHigh && !state.isRunning
    Column(
        modifier = modifier
            .testTag("guide")
            .drawWithContent { if (!isHidden) drawContent() }
            .background(Color.Black.copy(alpha = 0.5f), MaterialTheme.shapes.large)
            .padding(horizontal = 8.dp, vertical = 8.dp),
        verticalArrangement = turningColumn(Arrangement.spacedBy(4.dp)),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            stringResource(wordsFor(state)),
            color = Color.White,
            style = MaterialTheme.typography.titleMedium,
            textAlign = TextAlign.Center,
            onTextLayout = { if (it.didOverflowHeight) isTooHigh = true },
            modifier = Modifier.then(if (scrolls) Modifier.verticalScroll(scroll) else Modifier).testTag("hint").semantics {
                // What has to be put right cannot wait until the progress is spoken.
                val isUrgent = advice?.hint != null && advice.hint != Hint.TURN && !state.isEnding
                liveRegion = if (isUrgent) LiveRegionMode.Assertive else LiveRegionMode.Polite
            },
        )
        if (!state.isRunning) return@Column
        Growing(state, Modifier.weight(1f, fill = false).quarterTurned(-askew))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                stringResource(R.string.panorama_progress, (advice?.covered ?: 0f).toInt() / SPOKEN_DEGREES * SPOKEN_DEGREES),
                color = Color.White,
                modifier = Modifier.testTag("progress").semantics { liveRegion = LiveRegionMode.Polite },
            )
            // Upright in the world, like the strip.
            Level(
                heldDisplayDegrees(displayDegrees, phoneDegrees),
                Modifier.quarterTurned(-askew).testTag("level").size(64.dp, 32.dp).clipToBounds(),
                part = 1.75f,
                gravity,
            )
        }
    }
}

/** The panorama so far, with room on the side to which it grows. Left is left in the world, in any language. */
@Composable
private fun Growing(state: PanoramaState, modifier: Modifier) {
    val picture = rememberPicture(state.strip)
    val direction = state.advice?.direction
    val isTurning = state.advice != null && !state.isEnding
    Row(
        modifier = modifier.fillMaxWidth().height(STRIP_HEIGHT),
        horizontalArrangement = when (direction) {
            Direction.LEFT -> Arrangement.Absolute.spacedBy(4.dp, AbsoluteAlignment.Right)
            Direction.RIGHT -> Arrangement.Absolute.spacedBy(4.dp, AbsoluteAlignment.Left)
            null -> Arrangement.Absolute.SpaceBetween
        },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (isTurning && direction != Direction.RIGHT) Arrow(isRight = false)
        picture?.let {
            Image(
                it,
                contentDescription = null,
                contentScale = ContentScale.FillBounds,
                modifier = Modifier
                    .weight(1f, fill = false)
                    .heightIn(max = STRIP_HEIGHT)
                    .aspectRatio(it.width.toFloat() / it.height, matchHeightConstraintsFirst = true)
                    .testTag("strip"),
            )
        }
        if (isTurning && direction != Direction.LEFT) Arrow(isRight = true)
    }
}

/** The hint says the same in words. */
@Composable
private fun Arrow(isRight: Boolean) = Icon(
    painterResource(R.drawable.ic_turn_left),
    contentDescription = null,
    tint = Color.White,
    modifier = Modifier
        .testTag(if (isRight) "arrow right" else "arrow left")
        .size(32.dp)
        .rotate(if (isRight) 180f else 0f),
)

/** The picture before stays until the next one is ready, and is then given up. */
@Composable
private fun rememberPicture(strip: Strip?): ImageBitmap? {
    val picture by produceState<ImageBitmap?>(null, strip) {
        value = strip?.let {
            withContext(Dispatchers.Default) {
                Bitmap.createBitmap(it.argb, it.width, it.height, Bitmap.Config.ARGB_8888).asImageBitmap()
            }
        }
    }
    return picture
}

/** Turns the content clockwise by a multiple of 90 degrees, together with the room it takes. */
private fun Modifier.quarterTurned(degrees: Int): Modifier {
    if (degrees % 360 == 0) return this
    val isAcross = degrees % 180 != 0
    // Standing on end, it must leave room for the rest.
    return layout { measurable, room ->
        val placeable = measurable.measure(
            if (isAcross) Constraints(maxWidth = room.maxHeight, maxHeight = room.maxWidth) else room,
        )
        val width = if (isAcross) placeable.height else placeable.width
        val height = if (isAcross) placeable.width else placeable.height
        layout(width, height) {
            placeable.placeWithLayer((width - placeable.width) / 2, (height - placeable.height) / 2) {
                rotationZ = degrees.toFloat()
            }
        }
    }.widthIn(max = LONGEST_ON_END)
}

@StringRes
private fun wordsFor(state: PanoramaState): Int {
    val advice = state.advice
    return when {
        !state.isRunning -> if (state.isSaving) R.string.panorama_saving else R.string.panorama_begin
        state.isEnding && !state.isOrdinary -> R.string.panorama_joining
        advice == null -> R.string.panorama_wait
        else -> when (advice.hint) {
            Hint.TURN -> R.string.panorama_turn
            Hint.SLOWER -> R.string.panorama_slower
            Hint.HIGHER -> R.string.panorama_higher
            Hint.LOWER -> R.string.panorama_lower
            Hint.LEVEL -> R.string.panorama_level
            null -> when (advice.direction) {
                Direction.LEFT -> R.string.panorama_go_left
                Direction.RIGHT -> R.string.panorama_go_right
                null -> R.string.panorama_turn
            }
        }
    }
}

/**
 * Makes every photo felt as one light pulse, and the end as two strong ones. Android offers kinds of feedback and each
 * phone decides how long they are, so the rhythm tells them apart. Lengths of our own would need another permission.
 * Android leaves all of it out if touch feedback is off in the system.
 */
@Composable
internal fun PanoramaFeel(state: PanoramaState) {
    val haptics = LocalHapticFeedback.current
    val pulses = remember { Pulses() }
    // The second pulse must come even if the state has changed meanwhile.
    val scope = rememberCoroutineScope()
    LifecycleStartEffect(pulses) { onStopOrDispose { pulses.forget() } }
    LaunchedEffect(state.isRunning, state.isEnding, state.advice?.covered) {
        when (pulses.next(state)) {
            Pulse.PHOTO -> haptics.performHapticFeedback(HapticFeedbackType.ContextClick)
            Pulse.END -> scope.launch {
                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                delay(BETWEEN_PULSES_MS)
                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
            }
            null -> Unit
        }
    }
}

internal enum class Pulse { PHOTO, END }

/** Compares each state with the one before, since a state in between may never be shown. */
internal class Pulses {
    private var covered: Float? = null
    private var isTurning = false

    fun next(state: PanoramaState): Pulse? {
        val now = state.advice?.covered ?: 0f
        val before = covered
        val wasTurning = isTurning
        covered = now
        isTurning = state.advice != null && !state.isEnding
        return when {
            before == null -> null
            wasTurning && !isTurning -> Pulse.END
            isTurning && now > before -> Pulse.PHOTO
            else -> null
        }
    }

    /** What happens while the screen is away is not made up for later. */
    fun forget() {
        covered = null
        isTurning = false
    }
}

private val STRIP_HEIGHT = 64.dp
private val LONGEST_ON_END = 160.dp
private const val SPOKEN_DEGREES = 30
private const val BETWEEN_PULSES_MS = 150L
