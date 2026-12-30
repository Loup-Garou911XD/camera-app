// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.core.camera.camera2

import android.content.Context
import android.media.MediaCodec
import android.media.MediaRecorder
import android.os.Build
import android.os.SystemClock
import android.system.ErrnoException
import android.system.Os
import io.github.loupgarou911xd.camera.core.camera.RecordingResult
import io.github.loupgarou911xd.camera.core.camera.RecordingTarget
import io.github.loupgarou911xd.camera.core.camera.StopCause
import io.github.loupgarou911xd.camera.core.settings.VideoCodec
import io.github.loupgarou911xd.camera.core.settings.VideoProfile
import java.io.File
import java.io.FileDescriptor
import java.io.IOException

/**
 * Records clips through one surface that stays the same between clips, so that starting one does not
 * interrupt the preview. Use it only on the camera thread.
 */
internal class VideoRecorder(private val context: Context, private val profile: VideoProfile) {
    val surface = MediaCodec.createPersistentInputSurface()

    private var recorder: MediaRecorder? = null
    private var recordedMs = 0L
    private var runningSince: Long? = null

    val isRecording get() = recorder != null

    /** Whether the camera should send frames to [surface]. Turned off before [stop]. */
    var takesFrames = false

    /** The surface has no size until an encoder has used it once, and the camera needs the size. */
    @Throws(IOException::class)
    fun prepareSurface() {
        val unused = File.createTempFile("surface", ".mp4", context.cacheDir)
        val recorder = newRecorder()
        try {
            configure(recorder, withAudio = false)
            recorder.setOutputFile(unused)
            recorder.prepare()
        } catch (e: RuntimeException) {
            throw IOException("The encoder refused these settings", e)
        } finally {
            recorder.release()
            unused.delete()
        }
    }

    /** [onEnded] is called if recording cannot go on. The caller must then call [stop]. */
    @Throws(IOException::class)
    fun start(target: RecordingTarget, rotation: Int, onEnded: (StopCause) -> Unit) {
        val recorder = newRecorder()
        try {
            configure(recorder, target.withAudio)
            recorder.setOutputFile(target.file.fileDescriptor)
            recorder.setOrientationHint(rotation)
            target.location?.let { recorder.setLocation(it.latitude.toFloat(), it.longitude.toFloat()) }
            recorder.setMaxFileSize(roomFor(target.file.fileDescriptor))
            recorder.setOnInfoListener { _, what, _ ->
                if (what == MediaRecorder.MEDIA_RECORDER_INFO_MAX_FILESIZE_REACHED) onEnded(StopCause.NO_SPACE)
            }
            recorder.setOnErrorListener { _, _, _ -> onEnded(StopCause.INTERRUPTED) }
            recorder.prepare()
            recorder.start()
        } catch (e: IOException) {
            recorder.release()
            throw e
        } catch (e: RuntimeException) {
            // The recorder reports a busy microphone or encoder this way.
            recorder.release()
            throw IOException("Recording did not start", e)
        }
        recordedMs = 0
        runningSince = SystemClock.elapsedRealtime()
        this.recorder = recorder
        takesFrames = true
    }

    fun pause() {
        recorder?.pause()
        recordedMs = elapsedMs()
        runningSince = null
    }

    fun resume() {
        recorder?.resume()
        runningSince = SystemClock.elapsedRealtime()
    }

    fun stop(cause: StopCause): RecordingResult {
        val current = checkNotNull(recorder) { "Not recording" }
        val duration = elapsedMs()
        recorder = null
        runningSince = null
        takesFrames = false
        val hasContent = try {
            current.stop()
            true
        } catch (_: RuntimeException) {
            // Thrown when nothing had been recorded yet. The file is then unusable.
            false
        } finally {
            current.release()
        }
        return RecordingResult(duration, cause, hasContent)
    }

    fun release() = surface.release()

    private fun elapsedMs() = recordedMs + (runningSince?.let { SystemClock.elapsedRealtime() - it } ?: 0)

    private fun newRecorder() = if (Build.VERSION.SDK_INT >= 31) {
        MediaRecorder(context)
    } else {
        @Suppress("DEPRECATION")
        MediaRecorder()
    }

    private fun configure(recorder: MediaRecorder, withAudio: Boolean) = recorder.run {
        if (withAudio) setAudioSource(MediaRecorder.AudioSource.CAMCORDER)
        setVideoSource(MediaRecorder.VideoSource.SURFACE)
        setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
        setVideoSize(profile.size.width, profile.size.height)
        setVideoFrameRate(profile.fps)
        setVideoEncodingBitRate(profile.bitRate)
        setVideoEncoder(
            when (profile.codec) {
                VideoCodec.H264 -> MediaRecorder.VideoEncoder.H264
                VideoCodec.HEVC -> MediaRecorder.VideoEncoder.HEVC
            },
        )
        if (withAudio) {
            setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            setAudioEncodingBitRate(AUDIO_BIT_RATE)
            setAudioSamplingRate(AUDIO_SAMPLE_RATE)
        }
        // Unqualified, this would be the recorder's own surface, which does not exist yet.
        setInputSurface(this@VideoRecorder.surface)
    }

    /** Leaves enough space for the clip's index, which is written at the end. Zero means no limit. */
    private fun roomFor(file: FileDescriptor): Long = try {
        val disk = Os.fstatvfs(file)
        (disk.f_bavail * disk.f_frsize - RESERVE_BYTES).coerceAtLeast(1)
    } catch (_: ErrnoException) {
        0
    }

    private companion object {
        const val AUDIO_BIT_RATE = 192_000
        const val AUDIO_SAMPLE_RATE = 48_000
        const val RESERVE_BYTES = 50_000_000L
    }
}
