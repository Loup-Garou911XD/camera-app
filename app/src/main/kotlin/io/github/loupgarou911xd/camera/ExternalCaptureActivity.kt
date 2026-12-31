// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera

import android.content.Intent
import android.graphics.Bitmap
import android.media.ThumbnailUtils
import android.net.Uri
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.util.Size
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.core.content.IntentCompat
import androidx.core.graphics.scale
import androidx.core.net.toUri
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import dagger.hilt.android.AndroidEntryPoint
import io.github.loupgarou911xd.camera.core.camera.CameraEngine
import io.github.loupgarou911xd.camera.core.camera.CaptureMode
import io.github.loupgarou911xd.camera.core.media.AndroidDngWriter
import io.github.loupgarou911xd.camera.core.media.AndroidImageEncoder
import io.github.loupgarou911xd.camera.core.media.CacheStorage
import io.github.loupgarou911xd.camera.core.media.FileNamer
import io.github.loupgarou911xd.camera.core.media.MediaStorage
import io.github.loupgarou911xd.camera.core.media.PendingVideoSaver
import io.github.loupgarou911xd.camera.core.media.QueuedPhotoSaver
import io.github.loupgarou911xd.camera.core.settings.AppSettings
import io.github.loupgarou911xd.camera.core.settings.SettingsRepository
import io.github.loupgarou911xd.camera.core.settings.StillFormat
import io.github.loupgarou911xd.camera.core.ui.CameraTheme
import io.github.loupgarou911xd.camera.feature.capture.AndroidSeriesHost
import io.github.loupgarou911xd.camera.feature.capture.CaptureViewModel
import io.github.loupgarou911xd.camera.feature.capture.LocationSource
import io.github.loupgarou911xd.camera.feature.capture.Microphone
import io.github.loupgarou911xd.camera.feature.capture.RequestedShot
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.time.Clock
import javax.inject.Inject
import kotlin.math.max
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** True if [folder] is at or above this address, however either of them is written. */
internal fun Uri.isInside(folder: Uri): Boolean =
    provider == folder.provider && pathSegments.take(folder.pathSegments.size) == folder.pathSegments

/** Android also accepts a user's number in front, as in "0@media". */
private val Uri.provider get() = authority.orEmpty().substringAfterLast('@')

/** Takes one photo or clip for another app. Nothing leaves the app's cache until the user agrees. */
@AndroidEntryPoint
class ExternalCaptureActivity : ComponentActivity() {
    @Inject lateinit var engine: CameraEngine
    @Inject lateinit var encoder: AndroidImageEncoder
    @Inject lateinit var gallery: MediaStorage
    @Inject lateinit var settings: SettingsRepository
    @Inject lateinit var location: LocationSource
    @Inject lateinit var microphone: Microphone

    private val folder by lazy { File(cacheDir, "requested") }
    private val wantsVideo get() = intent.action == MediaStore.ACTION_VIDEO_CAPTURE

    private val viewModel: CaptureViewModel by viewModels {
        viewModelFactory { initializer { newViewModel() } }
    }

    private fun newViewModel(): CaptureViewModel {
        // Left over if an earlier request was cut short.
        folder.deleteRecursively()
        val cache = CacheStorage(folder)
        val namer = FileNamer(Clock.systemDefaultZone())
        val background = CoroutineScope(Dispatchers.Default + SupervisorJob())
        return CaptureViewModel(
            engine,
            QueuedPhotoSaver(background, encoder, cache, namer, AndroidDngWriter()),
            PendingVideoSaver(background, cache, namer, freeBytes = { cacheDir.usableSpace }),
            RequestSettings(settings),
            location,
            microphone,
            encoder,
            AndroidSeriesHost(applicationContext),
        ).also { it.useOnly(if (wantsVideo) CaptureMode.VIDEO else CaptureMode.PHOTO) }
    }

    /** Other apps expect a JPEG, whatever the user prefers for their own photos. */
    private class RequestSettings(private val own: SettingsRepository) : SettingsRepository by own {
        override val settings = own.settings.map { it.copy(format = StillFormat.JPEG, folderUri = null) }

        override suspend fun update(change: (AppSettings) -> AppSettings) = own.update {
            change(it).copy(format = it.format, folderUri = it.folderUri)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent { CameraTheme { RequestedShot(viewModel, onUse = ::hand) } }
    }

    private fun hand(shot: File) {
        lifecycleScope.launch {
            try {
                setResult(RESULT_OK, withContext(NonCancellable + Dispatchers.IO) { deliver(shot) })
            } catch (e: CancellationException) {
                throw e
            } catch (_: IOException) {
                refuse()
            } catch (_: RuntimeException) {
                // Providers answer a bad target with all kinds of unchecked exceptions.
                refuse()
            }
            finish()
        }
    }

    private fun refuse() {
        setResult(RESULT_CANCELED)
        Toast.makeText(this, R.string.cannot_hand_over, Toast.LENGTH_LONG).show()
    }

    private suspend fun deliver(shot: File): Intent {
        val target = IntentCompat.getParcelableExtra(intent, MediaStore.EXTRA_OUTPUT, Uri::class.java)
        if (target != null) {
            if (isOwn(target)) throw SecurityException("Not the other app's file")
            val output = contentResolver.openOutputStream(target, "wt") ?: throw IOException("No output")
            output.use { to -> shot.inputStream().use { it.copyTo(to) } }
            return Intent()
        }
        if (!wantsVideo) return Intent().putExtra("data", small(shot))
        return Intent().setDataAndType(keep(shot), "video/mp4").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }

    /** The other app has nowhere to put the clip, so it goes to the gallery. */
    private suspend fun keep(clip: File): Uri {
        val media = gallery.create(clip.name, "video/mp4", folderUri = null)
        var kept = false
        try {
            ParcelFileDescriptor.AutoCloseOutputStream(media.descriptor).use { to ->
                clip.inputStream().use { it.copyTo(to) }
            }
            return media.publish().toUri().also { kept = true }
        } finally {
            if (!kept) media.discard()
        }
    }

    /** Results travel through a channel that holds about 1 MB. */
    private fun small(photo: File): Bitmap {
        val picture = ThumbnailUtils.createImageThumbnail(photo, Size(SMALL_PX, SMALL_PX), null)
        val longest = max(picture.width, picture.height)
        if (longest <= SMALL_PX) return picture
        return picture.scale(picture.width * SMALL_PX / longest, picture.height * SMALL_PX / longest)
    }

    /**
     * This app may write to its own files, its own photos and the user's chosen folder. Another app
     * must not be able to use that by naming one of them as the place for its picture.
     */
    private fun isOwn(target: Uri): Boolean {
        if (target.scheme != "content") return true
        val authority = target.provider
        if (authority == packageName || authority.startsWith("$packageName.")) return true
        if (contentResolver.persistedUriPermissions.any { target.isInside(it.uri) }) return true
        if (authority != MediaStore.AUTHORITY) return false
        val owner = arrayOf(MediaStore.MediaColumns.OWNER_PACKAGE_NAME)
        return contentResolver.query(target, owner, null, null, null)?.use {
            it.moveToFirst() && it.getString(0) == packageName
        } ?: false
    }

    override fun onDestroy() {
        super.onDestroy()
        if (isFinishing) folder.deleteRecursively()
    }

    private companion object {
        const val SMALL_PX = 384
    }
}
