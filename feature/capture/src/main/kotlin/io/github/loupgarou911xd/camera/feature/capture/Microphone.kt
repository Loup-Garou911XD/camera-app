// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.feature.capture

fun interface Microphone {
    /** Whether the user lets this app record sound. */
    fun isAllowed(): Boolean
}
