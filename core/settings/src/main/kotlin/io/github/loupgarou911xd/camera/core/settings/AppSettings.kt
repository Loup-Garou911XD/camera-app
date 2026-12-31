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
    val raw: RawChoice = RawChoice.OFF,
    /** Whether the user has read what a RAW file gives away. */
    val rawExplained: Boolean = false,
    val histogram: Boolean = false,
    val peaking: Boolean = false,
    val zebra: Boolean = false,
    val autoLevel: Boolean = false,
    val series: SeriesKind = SeriesKind.OFF,
    val exposureShots: Int = 3,
    val exposureStep: ExposureStep = ExposureStep.ONE,
    val focusShots: Int = 5,
    /** 0 means until the user stops. */
    val trailMinutes: Int = 30,
    val keepTrailShots: Boolean = false,
    val headsetShutter: Boolean = true,
    val night: NightChoice = NightChoice.AUTO,
) {
    companion object {
        val EXPOSURE_SHOTS = listOf(3, 5, 7)
        val FOCUS_SHOTS = 3..10
        val TRAIL_MINUTES = listOf(15, 30, 60, 0)
    }
}
