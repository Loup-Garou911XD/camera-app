// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.core.media

import android.database.Cursor
import android.database.MatrixCursor
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.provider.DocumentsProvider
import java.io.File
import java.io.FileNotFoundException

/** One folder in the cache. The ID of a file is its name. */
class FolderProvider : DocumentsProvider() {
    private val folder get() = File(context!!.cacheDir, "chosen").apply { mkdirs() }

    override fun onCreate() = true

    override fun queryRoots(projection: Array<String>?): Cursor = MatrixCursor(arrayOf("root_id"))

    override fun queryDocument(id: String, projection: Array<String>?): Cursor = MatrixCursor(arrayOf("document_id"))

    override fun queryChildDocuments(parent: String, projection: Array<String>?, order: String?): Cursor =
        MatrixCursor(arrayOf("document_id"))

    override fun isChildDocument(parent: String, id: String) = parent == "root"

    override fun createDocument(parent: String, mime: String, name: String): String {
        File(folder, name).createNewFile()
        return name
    }

    override fun openDocument(id: String, mode: String, signal: CancellationSignal?): ParcelFileDescriptor =
        ParcelFileDescriptor.open(File(folder, id), ParcelFileDescriptor.parseMode(mode))

    override fun deleteDocument(id: String) {
        if (!File(folder, id).delete()) throw FileNotFoundException(id)
    }
}
