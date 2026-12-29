// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.core.camera

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** A shareable description of the cameras. It must never hold anything that identifies the user. */
object DeviceReport {
    private val json = Json { prettyPrint = true }

    @Serializable
    private data class Report(
        val device: DeviceInfo,
        val lenses: List<LensCapabilities>,
        val quirks: List<Quirk>,
        val errors: List<String>,
    )

    fun toJson(
        device: DeviceInfo,
        lenses: List<LensCapabilities>,
        quirks: List<Quirk>,
        errors: List<String>,
    ): String = json.encodeToString(Report(device, lenses, quirks, errors))
}
