// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.core.camera

import io.github.loupgarou911xd.camera.core.settings.PixelSize
import kotlinx.serialization.Serializable

@Serializable
data class DeviceInfo(val manufacturer: String, val model: String, val sdk: Int)

@Serializable
sealed interface Quirk {
    /** The camera advertises this size but does not deliver usable frames. */
    @Serializable
    data class ExcludeSize(val size: PixelSize) : Quirk
}

/** [symptom] says what goes wrong without the quirk, so it can be removed once it no longer applies. */
data class QuirkEntry(val symptom: String, val matches: (DeviceInfo) -> Boolean, val quirk: Quirk)

class QuirkRegistry(private val entries: List<QuirkEntry>) {
    fun activeFor(device: DeviceInfo): List<Quirk> = entries.filter { it.matches(device) }.map { it.quirk }

    fun apply(device: DeviceInfo, lens: LensCapabilities): LensCapabilities =
        activeFor(device).fold(lens) { current, quirk ->
            when (quirk) {
                is Quirk.ExcludeSize -> current.copy(
                    jpegSizes = current.jpegSizes - quirk.size,
                    slowJpegSizes = current.slowJpegSizes - quirk.size,
                    slowYuvSizes = current.slowYuvSizes - quirk.size,
                    yuvSizes = current.yuvSizes - quirk.size,
                    previewSizes = current.previewSizes - quirk.size,
                )
            }
        }

    companion object {
        /** Quirks confirmed on real devices. */
        val Default = QuirkRegistry(emptyList())
    }
}
