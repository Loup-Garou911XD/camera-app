// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.core.settings

import kotlinx.serialization.Serializable

@Serializable
data class PixelSize(val width: Int, val height: Int)

@Serializable
enum class StillFormat { JPEG, HEIC, WEBP, PNG }

@Serializable
enum class VideoCodec { H264, HEVC }

@Serializable
data class VideoProfile(val size: PixelSize, val fps: Int, val codec: VideoCodec, val bitRate: Int)

/** Whether a shot in Pro mode gives a photo, the sensor's own data, or both. */
enum class RawChoice { OFF, WITH_PHOTO, ONLY }

/** What the shutter does in Pro mode instead of taking a single photo. */
enum class SeriesKind { OFF, EXPOSURE, FOCUS, STAR_TRAILS }

enum class ExposureStep(val stops: Float) { THIRD(1 / 3f), HALF(0.5f), ONE(1f), TWO(2f) }

/** Whether photos are merged from several shots: when it is dark, always or never. */
enum class MergeChoice { AUTO, NIGHT, HDR, OFF }
