// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.core.settings

enum class PrivacyLevel { PRIVATE, STANDARD }

enum class VolumeKeyAction { SHUTTER, ZOOM, SYSTEM }

data class AppSettings(
    val privacy: PrivacyLevel = PrivacyLevel.PRIVATE,
    val saveLocation: Boolean = false,
    val format: StillFormat = StillFormat.JPEG,
    val quality: Int = 95,
    val grid: Boolean = false,
    val level: Boolean = false,
    val timerSeconds: Int = 0,
    val volumeKeys: VolumeKeyAction = VolumeKeyAction.SHUTTER,
    val folderUri: String? = null,
    val video: VideoProfile? = null,
    val stabilize: Boolean = true,
)
