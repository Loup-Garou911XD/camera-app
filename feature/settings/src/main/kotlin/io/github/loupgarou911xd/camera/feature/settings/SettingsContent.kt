// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.feature.settings

import android.provider.DocumentsContract
import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import io.github.loupgarou911xd.camera.core.camera.VideoProfiles
import io.github.loupgarou911xd.camera.core.settings.AppSettings
import io.github.loupgarou911xd.camera.core.settings.PrivacyLevel
import io.github.loupgarou911xd.camera.core.settings.StillFormat
import io.github.loupgarou911xd.camera.core.settings.VideoCodec
import io.github.loupgarou911xd.camera.core.settings.VideoProfile
import io.github.loupgarou911xd.camera.core.settings.VolumeKeyAction
import io.github.loupgarou911xd.camera.core.ui.R as UiR

private sealed interface Entry {
    val title: String
    val summary: String

    class Action(override val title: String, override val summary: String, val onClick: () -> Unit) : Entry

    class Toggle(
        override val title: String,
        override val summary: String,
        val on: Boolean,
        val onToggle: (Boolean) -> Unit,
    ) : Entry

    class Choice(
        override val title: String,
        override val summary: String,
        val options: List<Option>,
    ) : Entry
}

private class Option(val name: String, val note: String?, val selected: Boolean, val onSelect: () -> Unit)

/** The settings list without its data sources, so that it can be tested with any settings. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SettingsContent(
    settings: AppSettings,
    supportsHeic: Boolean,
    videoProfiles: List<VideoProfile>,
    onChange: ((AppSettings) -> AppSettings) -> Unit,
    onEnableLocation: () -> Unit,
    onChooseFolder: () -> Unit,
    onExportReport: () -> Unit,
    onBack: () -> Unit,
) {
    var query by rememberSaveable { mutableStateOf("") }
    val entries = photoEntries(settings, supportsHeic, onChange, onEnableLocation, onChooseFolder) +
        videoEntries(settings, videoProfiles, onChange) +
        viewfinderEntries(settings, onChange) +
        Entry.Action(
            stringResource(R.string.export_report),
            stringResource(R.string.export_report_summary),
            onExportReport,
        )
    val wanted = query.trim()
    val shown = entries.filter { it.title.contains(wanted, true) || it.summary.contains(wanted, true) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.settings_title)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(painterResource(UiR.drawable.ic_back), stringResource(R.string.back))
                    }
                },
            )
        },
    ) { insets ->
        Column(Modifier.padding(insets)) {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                label = { Text(stringResource(R.string.search_settings)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            )
            LazyColumn {
                items(shown, key = { it.title }) { EntryRow(it) }
            }
        }
    }
}

@Composable
private fun photoEntries(
    settings: AppSettings,
    supportsHeic: Boolean,
    onChange: ((AppSettings) -> AppSettings) -> Unit,
    onEnableLocation: () -> Unit,
    onChooseFolder: () -> Unit,
): List<Entry> = buildList {
    val isPrivate = settings.privacy == PrivacyLevel.PRIVATE
    // A straightened JPEG has to be compressed again.
    val needsQuality = settings.format == StillFormat.JPEG && settings.autoLevel
    add(
        Entry.Choice(
            stringResource(R.string.photo_format),
            formatName(settings.format),
            StillFormat.entries.filter { it != StillFormat.HEIC || supportsHeic }.map { format ->
                Option(formatName(format), stringResource(formatNote(format)), format == settings.format) {
                    onChange { it.copy(format = format) }
                }
            },
        ),
    )
    if (settings.format == StillFormat.HEIC || settings.format == StillFormat.WEBP || needsQuality) {
        add(
            Entry.Choice(
                stringResource(R.string.photo_quality),
                stringResource(R.string.percent, settings.quality),
                QUALITIES.map { quality ->
                    Option(stringResource(R.string.percent, quality), null, quality == settings.quality) {
                        onChange { it.copy(quality = quality) }
                    }
                },
            ),
        )
    }
    add(
        Entry.Action(
            stringResource(R.string.save_folder),
            settings.folderUri?.let(::folderName) ?: stringResource(R.string.default_folder),
            onChooseFolder,
        ),
    )
    if (settings.folderUri != null) {
        add(
            Entry.Action(stringResource(R.string.reset_folder), stringResource(R.string.default_folder)) {
                onChange { it.copy(folderUri = null) }
            },
        )
    }
    add(
        Entry.Toggle(
            stringResource(R.string.save_location),
            stringResource(if (isPrivate) R.string.location_needs_standard else R.string.save_location_summary),
            settings.saveLocation,
        ) { on -> if (on) onEnableLocation() else onChange { it.copy(saveLocation = false) } },
    )
    add(
        Entry.Toggle(
            stringResource(R.string.auto_level),
            stringResource(R.string.auto_level_summary),
            settings.autoLevel,
        ) { on -> onChange { it.copy(autoLevel = on) } },
    )
}

@Composable
private fun videoEntries(
    settings: AppSettings,
    profiles: List<VideoProfile>,
    onChange: ((AppSettings) -> AppSettings) -> Unit,
): List<Entry> = buildList {
    val current = VideoProfiles.closest(profiles, settings.video) ?: return@buildList
    add(
        Entry.Choice(
            stringResource(R.string.video_quality),
            qualityName(current),
            profiles.distinctBy { it.size to it.fps }.map { quality ->
                val selected = quality.size == current.size && quality.fps == current.fps
                Option(qualityName(quality), null, selected) {
                    val wanted = quality.copy(codec = current.codec)
                    onChange { it.copy(video = VideoProfiles.closest(profiles, wanted)) }
                }
            },
        ),
    )
    val formats = profiles.filter { it.size == current.size && it.fps == current.fps }.distinctBy { it.codec }
    if (formats.size > 1) {
        add(
            Entry.Choice(
                stringResource(R.string.video_format),
                codecName(current.codec),
                formats.map { format ->
                    Option(codecName(format.codec), stringResource(codecNote(format.codec)), format == current) {
                        onChange { it.copy(video = format) }
                    }
                },
            ),
        )
    }
    add(
        Entry.Toggle(
            stringResource(R.string.steady_video),
            stringResource(R.string.steady_video_summary),
            settings.stabilize,
        ) { on -> onChange { it.copy(stabilize = on) } },
    )
}

@Composable
private fun qualityName(profile: VideoProfile): String {
    val size = when (val lines = minOf(profile.size.width, profile.size.height)) {
        2160 -> "4K"
        1080 -> "Full HD"
        720 -> "HD"
        else -> "${lines}p"
    }
    return stringResource(R.string.video_quality_value, size, profile.fps)
}

private fun codecName(codec: VideoCodec) = when (codec) {
    VideoCodec.H264 -> "H.264"
    VideoCodec.HEVC -> "HEVC"
}

@StringRes
private fun codecNote(codec: VideoCodec) = when (codec) {
    VideoCodec.H264 -> R.string.h264_note
    VideoCodec.HEVC -> R.string.hevc_note
}

@Composable
private fun viewfinderEntries(
    settings: AppSettings,
    onChange: ((AppSettings) -> AppSettings) -> Unit,
): List<Entry> = listOf(
    Entry.Toggle(stringResource(R.string.grid), stringResource(R.string.grid_summary), settings.grid) { on ->
        onChange { it.copy(grid = on) }
    },
    Entry.Toggle(stringResource(R.string.level), stringResource(R.string.level_summary), settings.level) { on ->
        onChange { it.copy(level = on) }
    },
    Entry.Choice(
        stringResource(R.string.timer),
        timerName(settings.timerSeconds),
        TIMERS.map { seconds ->
            Option(timerName(seconds), null, seconds == settings.timerSeconds) {
                onChange { it.copy(timerSeconds = seconds) }
            }
        },
    ),
    Entry.Choice(
        stringResource(R.string.volume_keys),
        stringResource(volumeKeyName(settings.volumeKeys)),
        VolumeKeyAction.entries.map { action ->
            Option(stringResource(volumeKeyName(action)), null, action == settings.volumeKeys) {
                onChange { it.copy(volumeKeys = action) }
            }
        },
    ),
    Entry.Toggle(
        stringResource(R.string.headset_button),
        stringResource(R.string.headset_button_summary),
        settings.headsetShutter,
    ) { on -> onChange { it.copy(headsetShutter = on) } },
)

@Composable
private fun EntryRow(entry: Entry) {
    var choosing by remember { mutableStateOf(false) }
    val behaviour = when (entry) {
        is Entry.Action -> Modifier.clickable(onClick = entry.onClick)
        is Entry.Choice -> Modifier.clickable { choosing = true }
        is Entry.Toggle -> Modifier.toggleable(entry.on, role = Role.Switch, onValueChange = entry.onToggle)
    }
    ListItem(
        supportingContent = { Text(entry.summary) },
        trailingContent = { if (entry is Entry.Toggle) Switch(checked = entry.on, onCheckedChange = null) },
        modifier = behaviour,
    ) { Text(entry.title) }

    if (choosing && entry is Entry.Choice) ChoiceDialog(entry) { choosing = false }
}

@Composable
private fun ChoiceDialog(entry: Entry.Choice, onClose: () -> Unit) {
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(entry.title) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                for (option in entry.options) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .selectable(option.selected, role = Role.RadioButton) {
                                option.onSelect()
                                onClose()
                            }
                            .padding(vertical = 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected = option.selected, onClick = null)
                        Column {
                            Text(option.name)
                            option.note?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text(stringResource(R.string.cancel)) } },
    )
}

/** The part of the folder that a person would recognise, such as "Pictures/Trips". */
private fun folderName(uri: String): String = try {
    DocumentsContract.getTreeDocumentId(uri.toUri()).substringAfter(':')
} catch (_: IllegalArgumentException) {
    ""
}.ifEmpty { uri }

private fun formatName(format: StillFormat) = when (format) {
    StillFormat.JPEG -> "JPEG"
    StillFormat.HEIC -> "HEIC"
    StillFormat.WEBP -> "WebP"
    StillFormat.PNG -> "PNG"
}

@StringRes
private fun formatNote(format: StillFormat) = when (format) {
    StillFormat.JPEG -> R.string.jpeg_note
    StillFormat.HEIC -> R.string.heic_note
    StillFormat.WEBP -> R.string.webp_note
    StillFormat.PNG -> R.string.png_note
}

@Composable
private fun timerName(seconds: Int) =
    if (seconds == 0) stringResource(R.string.off) else pluralStringResource(R.plurals.timer_seconds, seconds, seconds)

@StringRes
private fun volumeKeyName(action: VolumeKeyAction) = when (action) {
    VolumeKeyAction.SHUTTER -> R.string.volume_shutter
    VolumeKeyAction.ZOOM -> R.string.volume_zoom
    VolumeKeyAction.SYSTEM -> R.string.volume_system
}

private val QUALITIES = listOf(100, 95, 90, 80, 70)
private val TIMERS = listOf(0, 3, 10)
