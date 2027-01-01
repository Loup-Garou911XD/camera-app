// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.feature.capture

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.net.toUri
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.loupgarou911xd.camera.core.camera.CaptureMode
import io.github.loupgarou911xd.camera.core.settings.PrivacyLevel
import io.github.loupgarou911xd.camera.core.settings.RawChoice

/**
 * On the lock screen, [whenUnlocked] asks the owner to unlock before it runs what it is given. Without
 * it, the phone is known to be unlocked. Without [onOpenSettings], the settings button is hidden.
 */
@Composable
fun CaptureScreen(
    onOpenSettings: (() -> Unit)?,
    whenUnlocked: ((() -> Unit) -> Unit)? = null,
    startMode: CaptureMode = CaptureMode.PHOTO,
    viewModel: CaptureViewModel = hiltViewModel(),
) = CameraPermissionGate {
    rememberSaveable {
        if (startMode != CaptureMode.PHOTO) viewModel.startIn(startMode)
        true
    }
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current

    LifecycleStartEffect(viewModel) {
        viewModel.onStart()
        onStopOrDispose { viewModel.onStop() }
    }
    var phoneDegrees by remember { mutableStateOf<Int?>(null) }
    DeviceRotationEffect {
        viewModel.onDeviceRotation(it)
        phoneDegrees = it
    }
    LaunchedEffect(whenUnlocked == null) { viewModel.setLocked(whenUnlocked != null) }
    AidsEffects(state, viewModel.aids)
    SeriesEffects(state, viewModel.series)
    MergeEffects(state, viewModel.merge)
    if (state.mode == CaptureMode.VIDEO) MicrophoneRequest()

    fun openInViewer(uri: String) {
        val view = Intent(Intent.ACTION_VIEW, uri.toUri()).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        try {
            context.startActivity(view)
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(context, R.string.no_photo_viewer, Toast.LENGTH_LONG).show()
        }
    }

    var viewing by remember { mutableStateOf(false) }
    val actions = remember(viewModel, whenUnlocked) {
        if (whenUnlocked == null) viewModel else LockedActions(viewModel, whenUnlocked)
    }

    CaptureContent(
        state = state,
        actions = actions,
        onOpenSettings = onOpenSettings,
        phoneDegrees = phoneDegrees,
        onOpenLastShot = { uri -> if (whenUnlocked == null) openInViewer(uri) else viewing = true },
        preview = { modifier ->
            val size = state.previewSize
            val lens = state.lens
            if (size != null && lens != null) {
                PreviewSurface(size, lens.sensorOrientation, viewModel::onPreviewTarget, modifier)
            }
        },
    )
    if (viewing && whenUnlocked != null) {
        SessionShots(
            shots = state.shots,
            onOpen = { uri -> whenUnlocked { openInViewer(uri) } },
            onClose = { viewing = false },
        )
    }
}

/** Lets anyone take pictures, but only the owner change what later pictures reveal. */
internal class LockedActions(
    private val actions: CaptureActions,
    private val whenUnlocked: (() -> Unit) -> Unit,
) : CaptureActions by actions {
    override fun onPrivacy(level: PrivacyLevel) = whenUnlocked { actions.onPrivacy(level) }

    /** RAW files say more about the phone than photos do, even private ones. */
    override val pro = object : ProActions by actions.pro {
        override fun onRaw(choice: RawChoice) = whenUnlocked { actions.pro.onRaw(choice) }
    }
}

/** Asks once. Without the microphone, clips are recorded without sound. */
@Composable
private fun MicrophoneRequest() {
    val context = LocalContext.current
    var asked by rememberSaveable { mutableStateOf(false) }
    val request = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    LaunchedEffect(Unit) {
        val permission = Manifest.permission.RECORD_AUDIO
        if (!asked && context.checkSelfPermission(permission) != PackageManager.PERMISSION_GRANTED) {
            asked = true
            request.launch(permission)
        }
    }
}
