// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.feature.capture

import io.github.loupgarou911xd.camera.core.camera.CameraEngine
import io.github.loupgarou911xd.camera.core.camera.CaptureControls
import io.github.loupgarou911xd.camera.core.camera.CaptureMode
import io.github.loupgarou911xd.camera.core.camera.CapturedFrame
import io.github.loupgarou911xd.camera.core.camera.LensCapabilities
import io.github.loupgarou911xd.camera.core.camera.ManualControls
import io.github.loupgarou911xd.camera.core.media.ImageEncoder
import io.github.loupgarou911xd.camera.core.media.PhotoJob
import io.github.loupgarou911xd.camera.core.media.SaveResult
import io.github.loupgarou911xd.camera.core.settings.PrivacyLevel
import io.github.loupgarou911xd.camera.core.settings.SettingsRepository
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow

/** What the camera is set to. [mode] is the mode in use, which can differ from the one that was wanted. */
data class CameraSetup(
    val mode: CaptureMode = CaptureMode.PHOTO,
    val lens: LensCapabilities? = null,
    val controls: CaptureControls = CaptureControls(),
    val isOpen: Boolean = false,
    /** Someone may be using the phone without having unlocked it. */
    val isLocked: Boolean = false,
    /** Another app waits for the photo. */
    val isForOtherApp: Boolean = false,
)

/** What the parts of the capture screen may use of the rest of it. */
interface ShotContext {
    val scope: CoroutineScope
    val engine: CameraEngine
    val settings: SettingsRepository
    val encoder: ImageEncoder
    val host: SeriesHost
    val liveFrames: LiveFrames

    val camera: CameraSetup

    /** How the phone is held, in degrees clockwise. */
    val deviceRotation: Int

    /** How far a photo taken now should turn to be level, or null. */
    fun tiltForPhoto(): Float?

    /** Starts with [camera] and follows every change. */
    val cameras: Flow<CameraSetup>

    /** Manual values are limited to the lens. The camera follows at once. */
    fun setControls(change: CaptureControls.() -> CaptureControls)

    /**
     * Waits until there is room for another photo, takes it and hands it over to be saved. [manual] and
     * [name] apply to this photo only. The name may depend on the privacy the photo is saved with. Returns false if it could not be taken, which is reported already.
     */
    suspend fun shoot(manual: ManualControls? = null, name: ((PrivacyLevel) -> String)? = null): Boolean

    /** Describes [frame] with the current settings. Closing the job's sources closes the frame. */
    suspend fun jobFor(frame: CapturedFrame, name: String? = null): PhotoJob

    /** Saves and shows the result, as if the photo had just been taken. */
    suspend fun save(job: PhotoJob): SaveResult

    fun report(message: CaptureMessage)
}

/** The phone itself, as far as a long series depends on it. */
interface SeriesHost {
    /** Private to the app. */
    val folder: File
    val batteryPercent: Int?
    val isCharging: Boolean

    /** Where photos are saved. */
    val freeBytes: Long

    /** Starts with the present state. */
    val heat: Flow<Heat>
    val heatNow: Heat
}

enum class Heat {
    FINE,

    /** The phone slows itself down, and feels it. */
    HOT,

    /** The phone has done what it can. Apps have to stop. */
    CRITICAL,
}
