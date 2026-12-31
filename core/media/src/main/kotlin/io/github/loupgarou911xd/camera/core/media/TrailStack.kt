// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.core.media

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BlendMode
import android.graphics.Canvas
import android.graphics.Paint
import java.io.File
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Puts the shots of a star trail on top of each other. The brightest value of every pixel stays, so moving
 * stars leave a line. Use it from one thread at a time.
 */
class TrailStack(private val folder: File) {
    private val name = UUID.randomUUID().toString()
    private val copy get() = File(folder, name + COPY)

    /** Null before the first shot. It changes with every further one. */
    var picture: Bitmap? = null
        private set

    /** Takes over [bitmap], so that no more than two full pictures are in memory. */
    fun add(bitmap: Bitmap) {
        val stacked = picture
        if (stacked == null) {
            picture = changeable(bitmap)
            return
        }
        Canvas(stacked).drawBitmap(bitmap, 0f, 0f, LIGHTEN)
        bitmap.recycle()
    }

    private fun changeable(bitmap: Bitmap): Bitmap {
        if (bitmap.isMutable) return bitmap
        val copy = bitmap.copy(Bitmap.Config.ARGB_8888, true) ?: throw IOException("Could not copy the picture")
        bitmap.recycle()
        return copy
    }

    /** Writes the picture so far to [folder] without loss. The copy before is replaced only at the very end. */
    suspend fun keep(): Unit = withContext(Dispatchers.IO) {
        val bitmap = picture ?: return@withContext
        folder.mkdirs()
        val part = File(folder, name + UNFINISHED)
        try {
            part.outputStream().use {
                if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) throw IOException("Could not write the picture")
                // Otherwise an empty battery could leave a complete name on incomplete data.
                it.fd.sync()
            }
            if (!part.renameTo(copy)) throw IOException("Could not replace the copy")
        } finally {
            part.delete()
        }
    }

    /** Hands over the finished picture. The copy stays until [discard]. */
    fun take(): Bitmap? = picture.also { picture = null }

    /** Removes the copy and lets go of the picture. */
    fun discard() {
        picture = null
        copy.delete()
    }

    /** The copy of a series that never finished, for example because the battery was empty. */
    class Leftover internal constructor(private val file: File) {
        /** Null if it cannot be read. */
        suspend fun picture(): Bitmap? = withContext(Dispatchers.IO) { BitmapFactory.decodeFile(file.path) }

        fun discard() {
            file.delete()
        }
    }

    companion object {
        private const val COPY = ".png"
        private const val UNFINISHED = ".part"
        private const val ABANDONED_MS = 60 * 60 * 1_000L
        private val LIGHTEN = Paint().apply { blendMode = BlendMode.LIGHTEN }

        /** The oldest copy in [folder], without reading it yet. Ask only while no series is running. */
        fun leftover(folder: File): Leftover? {
            val files = folder.listFiles().orEmpty()
            val longAgo = System.currentTimeMillis() - ABANDONED_MS
            files.filter { it.name.endsWith(UNFINISHED) && it.lastModified() < longAgo }.forEach { it.delete() }
            return files.filter { it.name.endsWith(COPY) }.minByOrNull { it.lastModified() }?.let(::Leftover)
        }
    }
}
