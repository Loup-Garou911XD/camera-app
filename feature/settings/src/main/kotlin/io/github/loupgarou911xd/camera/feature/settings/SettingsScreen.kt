// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.feature.settings

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import io.github.loupgarou911xd.camera.core.camera.CameraEngine
import io.github.loupgarou911xd.camera.core.media.AndroidImageEncoder
import io.github.loupgarou911xd.camera.core.settings.AppSettings
import io.github.loupgarou911xd.camera.core.settings.SettingsRepository
import io.github.loupgarou911xd.camera.core.settings.VideoProfile
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class SettingsUiState(
    val settings: AppSettings = AppSettings(),
    val supportsHeic: Boolean = false,
    /** What at least one of the cameras can record. */
    val videoProfiles: List<VideoProfile> = emptyList(),
)

@HiltViewModel
class SettingsViewModel @Inject constructor(
    @ApplicationContext context: Context,
    private val exporter: ReportExporter,
    private val repository: SettingsRepository,
    encoder: AndroidImageEncoder,
    engine: CameraEngine,
) : ViewModel() {
    private val resolver: ContentResolver = context.contentResolver

    // Asking for the phone's encoders is too slow for the main thread.
    private val heic = flow { emit(encoder.supportsHeic) }.flowOn(Dispatchers.Default)

    private val videoProfiles = engine.lenses.map { lenses -> lenses.flatMap { it.videoProfiles } }

    val state: StateFlow<SettingsUiState> = combine(repository.settings, heic, videoProfiles, ::SettingsUiState)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), SettingsUiState())

    fun change(edit: (AppSettings) -> AppSettings) {
        viewModelScope.launch { repository.update(edit) }
    }

    /** Keeps access to the chosen folder after a restart and gives up access to any earlier one. */
    fun useFolder(folder: Uri) {
        resolver.takePersistableUriPermission(folder, FOLDER_ACCESS)
        resolver.persistedUriPermissions.filter { it.uri != folder }
            .forEach { resolver.releasePersistableUriPermission(it.uri, FOLDER_ACCESS) }
        change { it.copy(folderUri = folder.toString()) }
    }

    suspend fun reportIntent(): Intent = exporter.shareIntent()

    private companion object {
        const val FOLDER_ACCESS = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
    }
}

@Composable
fun SettingsScreen(onBack: () -> Unit) {
    val viewModel: SettingsViewModel = hiltViewModel()
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val askForLocation = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { results ->
        if (results.values.any { it }) {
            viewModel.change { it.copy(saveLocation = true) }
        } else {
            Toast.makeText(context, R.string.location_denied, Toast.LENGTH_LONG).show()
        }
    }
    val pickFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { folder ->
        folder?.let(viewModel::useFolder)
    }

    SettingsContent(
        settings = state.settings,
        supportsHeic = state.supportsHeic,
        videoProfiles = state.videoProfiles,
        onChange = viewModel::change,
        onEnableLocation = {
            if (LOCATION.any { context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }) {
                viewModel.change { it.copy(saveLocation = true) }
            } else {
                askForLocation.launch(LOCATION)
            }
        },
        onChooseFolder = {
            try {
                pickFolder.launch(null)
            } catch (_: ActivityNotFoundException) {
                Toast.makeText(context, R.string.no_folder_picker, Toast.LENGTH_LONG).show()
            }
        },
        onExportReport = { scope.launch { context.startActivity(viewModel.reportIntent()) } },
        onBack = onBack,
    )
}

private val LOCATION = arrayOf(Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION)
