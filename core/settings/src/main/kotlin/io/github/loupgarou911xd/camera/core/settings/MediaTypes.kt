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
