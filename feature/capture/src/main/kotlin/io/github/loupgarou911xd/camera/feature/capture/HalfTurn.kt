// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.feature.capture

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection

/**
 * True when the phone is in landscape with its camera end on the right. The controls then swap ends and
 * order, so that each stays at the same place on the phone. Icons and text remain upright.
 */
internal val LocalHalfTurn = staticCompositionLocalOf { false }

@Composable
internal fun turningRow(arrangement: Arrangement.Horizontal): Arrangement.Horizontal =
    if (LocalHalfTurn.current) TurnedRow(arrangement) else arrangement

@Composable
internal fun turningColumn(arrangement: Arrangement.Vertical): Arrangement.Vertical =
    if (LocalHalfTurn.current) TurnedColumn(arrangement) else arrangement

private data class TurnedRow(private val base: Arrangement.Horizontal) : Arrangement.Horizontal {
    override val spacing get() = base.spacing

    override fun Density.arrange(
        totalSize: Int,
        sizes: IntArray,
        layoutDirection: LayoutDirection,
        outPositions: IntArray,
    ) {
        with(base) { arrange(totalSize, sizes, layoutDirection, outPositions) }
        turn(totalSize, sizes, outPositions)
    }
}

private data class TurnedColumn(private val base: Arrangement.Vertical) : Arrangement.Vertical {
    override val spacing get() = base.spacing

    override fun Density.arrange(totalSize: Int, sizes: IntArray, outPositions: IntArray) {
        with(base) { arrange(totalSize, sizes, outPositions) }
        turn(totalSize, sizes, outPositions)
    }
}

private fun turn(totalSize: Int, sizes: IntArray, positions: IntArray) {
    for (i in sizes.indices) positions[i] = totalSize - positions[i] - sizes[i]
}
