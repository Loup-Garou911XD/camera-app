// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.feature.settings

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.content.FileProvider
import dagger.hilt.android.qualifiers.ApplicationContext
import io.github.loupgarou911xd.camera.core.camera.CameraEngine
import io.github.loupgarou911xd.camera.core.camera.DeviceInfo
import io.github.loupgarou911xd.camera.core.camera.DeviceReport
import io.github.loupgarou911xd.camera.core.camera.QuirkRegistry
import java.io.File
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Writes the device report to private storage and lets the user pick where to send it. */
class ReportExporter @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val engine: CameraEngine,
    private val quirks: QuirkRegistry,
) {
    suspend fun shareIntent(): Intent = withContext(Dispatchers.IO) {
        val device = DeviceInfo(Build.MANUFACTURER, Build.MODEL, Build.VERSION.SDK_INT)
        val file = File(context.cacheDir, "reports/camera-report.json")
        file.parentFile?.mkdirs()
        file.writeText(
            DeviceReport.toJson(device, engine.lenses.value, quirks.activeFor(device), engine.recentErrors),
        )
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.reports", file)
        val send = Intent(Intent.ACTION_SEND)
            .setType("application/json")
            .putExtra(Intent.EXTRA_STREAM, uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        send.clipData = ClipData.newRawUri(null, uri)
        Intent.createChooser(send, null)
    }
}
