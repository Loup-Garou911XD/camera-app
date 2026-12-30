// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.feature.scan

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle

/**
 * Shows what the camera reads in scan mode. Place it over the capture screen. Actions that lead to
 * other apps run through [whenUnlocked].
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ScanResults(whenUnlocked: (() -> Unit) -> Unit = { it() }) {
    val viewModel: ScanViewModel = hiltViewModel()
    val result by viewModel.result.collectAsStateWithLifecycle()
    val context = LocalContext.current

    LifecycleStartEffect(viewModel) {
        viewModel.onStart()
        onStopOrDispose { viewModel.onStop() }
    }
    val content = result ?: return
    ModalBottomSheet(
        onDismissRequest = viewModel::onClose,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        ScanSheetContent(
            content = content,
            onCopy = {
                context.getSystemService(ClipboardManager::class.java)
                    .setPrimaryClip(ClipData.newPlainText(null, content.raw))
            },
            onShare = {
                val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, content.raw)
                whenUnlocked { context.startActivity(Intent.createChooser(send, null)) }
            },
            onOpen = { url -> whenUnlocked { context.open(url) } },
        )
    }
}

private fun Context.open(url: String) {
    try {
        startActivity(Intent(Intent.ACTION_VIEW, url.toUri()).addCategory(Intent.CATEGORY_BROWSABLE))
    } catch (_: ActivityNotFoundException) {
        Toast.makeText(this, R.string.no_browser, Toast.LENGTH_LONG).show()
    }
}

@Composable
internal fun ScanSheetContent(
    content: ScanContent,
    onCopy: () -> Unit,
    onShare: () -> Unit,
    onOpen: (String) -> Unit,
) {
    Column(Modifier.padding(horizontal = 24.dp).padding(bottom = 16.dp)) {
        val web = content as? ScanContent.Web
        Text(
            stringResource(if (web != null) R.string.web_address else R.string.text),
            style = MaterialTheme.typography.titleLarge,
        )
        if (web != null) {
            Text(
                stringResource(R.string.leads_to, web.asciiHost),
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.padding(top = 8.dp),
            )
        }
        SelectionContainer(
            Modifier.weight(1f, fill = false).padding(vertical = 16.dp).verticalScroll(rememberScrollState()),
        ) { Text(content.display) }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TextButton(onClick = onCopy) { Text(stringResource(R.string.copy)) }
            TextButton(onClick = onShare) { Text(stringResource(R.string.share)) }
            if (web != null) Button(onClick = { onOpen(web.url) }) { Text(stringResource(R.string.open)) }
        }
    }
}
