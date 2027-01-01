// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.core.media

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.MediaCodecList
import android.os.Build
import androidx.exifinterface.media.ExifInterface
import androidx.heifwriter.HeifWriter
import io.github.loupgarou911xd.camera.core.settings.PrivacyLevel
import io.github.loupgarou911xd.camera.core.settings.StillFormat
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.nio.ByteBuffer
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * What there was not enough memory for: [leftTilted] is true if the photo should have been straightened, and [isReduced]
 * if it should have been larger.
 */
class EncodedPhoto(val bytes: ByteArray, val leftTilted: Boolean = false, val isReduced: Boolean = false)

interface ImageEncoder {
    /** Returns the finished file. Throws [SanitizeException] if a private photo cannot be cleaned. */
    suspend fun encode(job: PhotoJob): EncodedPhoto

    /** Gives an upright picture. Does not close [source]. */
    suspend fun decode(source: PhotoSource, rotation: Int, mirrored: Boolean): Bitmap
}

/** The EXIF value for turning clockwise by [rotation] degrees and then flipping left to right. */
internal fun exifOrientation(rotation: Int, mirrored: Boolean): Int = when (rotation) {
    90 -> if (mirrored) ExifInterface.ORIENTATION_TRANSPOSE else ExifInterface.ORIENTATION_ROTATE_90
    180 -> if (mirrored) ExifInterface.ORIENTATION_FLIP_VERTICAL else ExifInterface.ORIENTATION_ROTATE_180
    270 -> if (mirrored) ExifInterface.ORIENTATION_TRANSVERSE else ExifInterface.ORIENTATION_ROTATE_270
    else -> if (mirrored) ExifInterface.ORIENTATION_FLIP_HORIZONTAL else ExifInterface.ORIENTATION_NORMAL
}

/**
 * All but the [context] lets tests act out a phone without enough memory. [beforeCopying] gets the width and height of
 * the copy, and [newBlock] makes room for a part of a file.
 */
class AndroidImageEncoder(
    private val context: Context,
    private val beforeCompressing: (Bitmap) -> Unit = {},
    private val beforeCopying: (width: Int, height: Int) -> Unit = { _, _ -> },
    private val newBlock: (size: Int) -> ByteArray = ::ByteArray,
    private val beforeDecoding: () -> Unit = {},
) : ImageEncoder {
    val supportsHeic: Boolean by lazy {
        MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.any { codec ->
            codec.isEncoder && codec.supportedTypes.any { it.lowercase(Locale.ROOT) in HEIC_ENCODERS }
        }
    }

    override suspend fun decode(source: PhotoSource, rotation: Int, mirrored: Boolean): Bitmap =
        withContext(Dispatchers.Default) { upright(source, rotation, mirrored) }

    /** Calls [onReduced] if a made picture has less than its full size. */
    private suspend fun upright(source: PhotoSource, rotation: Int, mirrored: Boolean, onReduced: () -> Unit = {}): Bitmap {
        if (source is PhotoSource.Picture) return source.bitmap
        beforeDecoding()
        if (source is PhotoSource.Made) return madeToBitmap(source, rotation, mirrored, onReduced)
        return turn(toBitmap(source), rotation, mirrored)
    }

    override suspend fun encode(job: PhotoJob): EncodedPhoto = withContext(Dispatchers.Default) {
        val source = requireNotNull(job.source) { "There is no photo to encode" }
        if (source is PhotoSource.Jpeg && job.format == StillFormat.JPEG && job.tilt == null) {
            EncodedPhoto(keepJpeg(source, job))
        } else {
            var isReduced = false
            val picture = try {
                upright(source, job.rotation, job.mirrored) { isReduced = true }
            } catch (e: OutOfMemoryError) {
                if (source !is PhotoSource.Jpeg || job.format != StillFormat.JPEG) throw e
                return@withContext EncodedPhoto(keepJpeg(source, job), leftTilted = true)
            }
            val level = if (job.tilt == null || source is PhotoSource.Picture) picture else straighten(picture, job.tilt)
            val finished = level ?: picture
            val file = if (source is PhotoSource.Made) compressFitting(finished, job) { isReduced = true } else compress(finished, job)
            EncodedPhoto(file, leftTilted = level == null, isReduced)
        }
    }

    /** The camera's own JPEG stays as it is; only its metadata changes. */
    private fun keepJpeg(source: PhotoSource.Jpeg, job: PhotoJob): ByteArray {
        val orientation = exifOrientation(job.rotation, job.mirrored)
        return when (job.privacy) {
            PrivacyLevel.PRIVATE -> JpegSanitizer.sanitize(source.bytes, orientation)
            PrivacyLevel.STANDARD -> withDetails(source.bytes, job.metadata, orientation)
        }
    }

    private fun toBitmap(source: PhotoSource): Bitmap = when (source) {
        is PhotoSource.Jpeg -> BitmapFactory.decodeByteArray(source.bytes, 0, source.bytes.size)
            ?: throw IOException("The camera returned an unreadable JPEG")

        is PhotoSource.Yuv -> yuvToBitmap(source)
        is PhotoSource.Picture -> source.bitmap
        is PhotoSource.Made -> error("Its rows come one by one")
    }

    /**
     * A made picture exists nowhere else, so it gets smaller rather than lost if memory runs out. The rows are let go at
     * the end. A plain variable would not do: a coroutine that has waited can hold its variables until the photo is encoded.
     */
    private suspend fun madeToBitmap(source: PhotoSource.Made, rotation: Int, mirrored: Boolean, onReduced: () -> Unit): Bitmap {
        if (source.isReduced) onReduced()
        val rows = AtomicReference<PhotoSource.Rows?>(source.make())
        try {
            repeat(MOST_HALVINGS) {
                try {
                    return turn(rowsToBitmap(rows), rotation, mirrored)
                } catch (_: OutOfMemoryError) {
                    rows.set(HalvedRows(rows.get()!!))
                    onReduced()
                }
            }
            return turn(rowsToBitmap(rows), rotation, mirrored)
        } finally {
            rows.set(null)
        }
    }

    /** Works on a few rows for each core at a time, which needs hardly any memory. */
    private suspend fun rowsToBitmap(rows: AtomicReference<PhotoSource.Rows?>): Bitmap {
        val width = rows.get()!!.width
        val height = rows.get()!!.height
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        var isDone = false
        try {
            val lines = Array(Runtime.getRuntime().availableProcessors() * ROWS_PER_CORE) { IntArray(width) }
            for (first in 0 until height step lines.size) {
                val count = minOf(lines.size, height - first)
                coroutineScope {
                    for (i in 0 until count) launch(Dispatchers.Default) { rows.get()!!.row(first + i, lines[i]) }
                }
                for (i in 0 until count) bitmap.setPixels(lines[i], 0, width, 0, first + i, width, 1)
            }
            isDone = true
        } finally {
            // The next attempt needs its memory at once.
            if (!isDone) bitmap.recycle()
        }
        return bitmap
    }

    /** Half as wide and high, without the last row and column if they have no neighbour. */
    private class HalvedRows(private val rows: PhotoSource.Rows) : PhotoSource.Rows {
        override val width = maxOf(1, rows.width / 2)
        override val height = maxOf(1, rows.height / 2)

        override fun row(y: Int, argb: IntArray) {
            val above = IntArray(rows.width).also { rows.row(y * 2, it) }
            val below = IntArray(rows.width).also { rows.row(minOf(y * 2 + 1, rows.height - 1), it) }
            for (x in 0 until width) {
                val next = minOf(x * 2 + 1, rows.width - 1)
                var colour = 0xFF shl 24
                for (shift in 0..16 step 8) {
                    fun at(line: IntArray, x: Int) = line[x] shr shift and 0xFF
                    colour = colour or ((at(above, x * 2) + at(above, next) + at(below, x * 2) + at(below, next) + 2) / 4 shl shift)
                }
                argb[x] = colour
            }
        }
    }

    /** Files such as PNG can need more memory than the picture had before. See [madeToBitmap]. */
    private fun compressFitting(bitmap: Bitmap, job: PhotoJob, onReduced: () -> Unit): ByteArray {
        val width = bitmap.width
        val height = bitmap.height
        var picture = bitmap
        var halvings = 0
        while (true) {
            try {
                // If there was no memory for the half either, this goes from the whole to the quarter.
                if (halvings > 0) picture = scaled(picture, maxOf(1, width shr halvings), maxOf(1, height shr halvings))
                return compress(picture, job)
            } catch (e: OutOfMemoryError) {
                if (halvings == MOST_HALVINGS) throw e
                halvings++
                onReduced()
            }
        }
    }

    private fun scaled(bitmap: Bitmap, width: Int, height: Int): Bitmap {
        if (bitmap.width == width && bitmap.height == height) return bitmap
        beforeCopying(width, height)
        return Bitmap.createScaledBitmap(bitmap, width, height, true).also { bitmap.recycle() }
    }

    /** Converts one row at a time to keep only a single full-size copy in memory. */
    private fun yuvToBitmap(source: PhotoSource.Yuv): Bitmap {
        val bitmap = Bitmap.createBitmap(source.width, source.height, Bitmap.Config.ARGB_8888)
        val pixels = IntArray(source.width)
        val yRow = ByteArray(source.y.rowStride)
        val uRow = ByteArray(source.u.rowStride)
        val vRow = ByteArray(source.v.rowStride)
        for (row in 0 until source.height) {
            source.y.readRow(row, yRow)
            if (row % 2 == 0) {
                source.u.readRow(row / 2, uRow)
                source.v.readRow(row / 2, vRow)
            }
            for (x in pixels.indices) {
                // Full-range BT.601 in 16-bit fixed point, which is what cameras produce for photos.
                val y = (yRow[x * source.y.pixelStride].toInt() and 0xFF) shl 16
                val u = (uRow[x / 2 * source.u.pixelStride].toInt() and 0xFF) - 128
                val v = (vRow[x / 2 * source.v.pixelStride].toInt() and 0xFF) - 128
                val r = ((y + 91_881 * v) shr 16).coerceIn(0, 255)
                val g = ((y - 22_554 * u - 46_802 * v) shr 16).coerceIn(0, 255)
                val b = ((y + 116_130 * u) shr 16).coerceIn(0, 255)
                pixels[x] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
            }
            bitmap.setPixels(pixels, 0, source.width, 0, row, source.width, 1)
        }
        return bitmap
    }

    /** The last row of a camera plane may be shorter than the others. */
    private fun YuvPlane.readRow(row: Int, into: ByteArray) {
        val view: ByteBuffer = buffer.duplicate()
        view.position(row * rowStride)
        view.get(into, 0, minOf(into.size, view.remaining()))
    }

    private fun turn(bitmap: Bitmap, rotation: Int, mirrored: Boolean): Bitmap {
        if (rotation == 0 && !mirrored) return bitmap
        val matrix = Matrix().apply {
            postRotate(rotation.toFloat())
            if (mirrored) postScale(-1f, 1f)
        }
        if (rotation % 180 == 0) beforeCopying(bitmap.width, bitmap.height) else beforeCopying(bitmap.height, bitmap.width)
        try {
            return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, false)
        } finally {
            bitmap.recycle()
        }
    }

    private fun compress(bitmap: Bitmap, job: PhotoJob): ByteArray {
        beforeCompressing(bitmap)
        val encoded = when (job.format) {
            StillFormat.HEIC -> return heic(bitmap, job)
            StillFormat.JPEG -> compress(bitmap, Bitmap.CompressFormat.JPEG, job.quality)
            StillFormat.PNG -> compress(bitmap, Bitmap.CompressFormat.PNG, job.quality)
            StillFormat.WEBP -> compress(bitmap, webpFormat(), job.quality)
        }
        val metadata = job.metadata ?: return encoded
        return withDetails(encoded, metadata, ExifInterface.ORIENTATION_NORMAL)
    }

    private fun compress(bitmap: Bitmap, format: Bitmap.CompressFormat, quality: Int): ByteArray {
        val output = Blocks(newBlock)
        val isDone = bitmap.compress(format, quality, output)
        // Android hides it, and WebP even seems to have succeeded.
        output.lack?.let { throw it }
        if (!isDone) throw IOException("Could not encode the photo")
        return output.toByteArray()
    }

    /** Keeps a file in blocks, since one buffer that grows needs up to three times the size of the file while it is copied. */
    private class Blocks(private val newBlock: (Int) -> ByteArray) : OutputStream() {
        private val blocks = mutableListOf<ByteArray>()
        private var size = 0

        /** Set if there was not enough memory for the whole file. */
        var lack: OutOfMemoryError? = null
            private set

        override fun write(byte: Int) = write(byteArrayOf(byte.toByte()), 0, 1)

        override fun write(bytes: ByteArray, from: Int, count: Int) {
            var written = 0
            while (written < count) {
                val at = size % BLOCK
                if (at == 0) blocks += block()
                val part = minOf(count - written, BLOCK - at)
                bytes.copyInto(blocks.last(), at, from + written, from + written + part)
                written += part
                size += part
            }
        }

        private fun block() = try {
            newBlock(BLOCK)
        } catch (e: OutOfMemoryError) {
            lack = e
            // The file is lost, and making it again may need this.
            blocks.clear()
            throw e
        }

        fun toByteArray(): ByteArray {
            val whole = ByteArray(size)
            for ((i, block) in blocks.withIndex()) block.copyInto(whole, i * BLOCK, 0, minOf(BLOCK, size - i * BLOCK))
            return whole
        }
    }

    @Suppress("DEPRECATION")
    private fun webpFormat() =
        if (Build.VERSION.SDK_INT >= 30) Bitmap.CompressFormat.WEBP_LOSSY else Bitmap.CompressFormat.WEBP

    private fun heic(bitmap: Bitmap, job: PhotoJob): ByteArray = withTemporaryFile { file ->
        val writer = HeifWriter.Builder(file.path, bitmap.width, bitmap.height, HeifWriter.INPUT_MODE_BITMAP)
            .setQuality(job.quality)
            .setMaxImages(1)
            .build()
        try {
            writer.use {
                it.start()
                it.addBitmap(bitmap)
                job.metadata?.let { metadata ->
                    val exif = exifBlock(metadata)
                    it.addExifData(0, exif, 0, exif.size)
                }
                it.stop(HEIC_TIMEOUT_MS)
            }
        } catch (e: IOException) {
            throw e
        } catch (e: Exception) {
            // The codec reports most problems as unchecked exceptions.
            throw IOException("Could not encode HEIC", e)
        }
        file.readBytes()
    }

    /** HeifWriter takes raw EXIF data, so it is lifted out of a tiny JPEG. */
    private fun exifBlock(metadata: PhotoMetadata): ByteArray {
        val pixel = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
        val jpeg = withDetails(
            compress(pixel, Bitmap.CompressFormat.JPEG, 90), metadata, ExifInterface.ORIENTATION_NORMAL,
        )
        var at = 2
        while (at + 4 <= jpeg.size) {
            val length = ((jpeg[at + 2].toInt() and 0xFF) shl 8) or (jpeg[at + 3].toInt() and 0xFF)
            if (jpeg[at + 1] == 0xE1.toByte()) return jpeg.copyOfRange(at + 4, at + 2 + length)
            at += 2 + length
        }
        throw IOException("No EXIF data was written")
    }

    private fun withDetails(photo: ByteArray, metadata: PhotoMetadata?, orientation: Int): ByteArray =
        withTemporaryFile { file ->
            file.writeBytes(photo)
            ExifInterface(file).apply {
                setAttribute(ExifInterface.TAG_ORIENTATION, orientation.toString())
                metadata?.let { describe(it) }
                saveAttributes()
            }
            file.readBytes()
        }

    private fun ExifInterface.describe(metadata: PhotoMetadata) {
        val time = metadata.takenAt.atZone(ZoneId.systemDefault())
        val dateTime = DATE_TIME.format(time)
        setAttribute(ExifInterface.TAG_DATETIME, dateTime)
        setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL, dateTime)
        setAttribute(ExifInterface.TAG_OFFSET_TIME_ORIGINAL, OFFSET.format(time))
        setAttribute(ExifInterface.TAG_MAKE, Build.MANUFACTURER)
        setAttribute(ExifInterface.TAG_MODEL, Build.MODEL)
        metadata.iso?.let { setAttribute(ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY, it.toString()) }
        metadata.exposureNs?.let { setAttribute(ExifInterface.TAG_EXPOSURE_TIME, (it / 1e9).toString()) }
        metadata.aperture?.let { setAttribute(ExifInterface.TAG_F_NUMBER, it.toString()) }
        metadata.focalLengthMm?.let {
            setAttribute(ExifInterface.TAG_FOCAL_LENGTH, "${(it * 1000).roundToInt()}/1000")
        }
        metadata.location?.let {
            setLatLong(it.latitude, it.longitude)
            if (it.hasAltitude()) setAltitude(it.altitude)
        }
    }

    private fun <T> withTemporaryFile(block: (File) -> T): T {
        val file = File.createTempFile("photo", null, context.cacheDir)
        return try {
            block(file)
        } finally {
            file.delete()
        }
    }

    private companion object {
        const val ROWS_PER_CORE = 4

        /** In bytes. */
        const val BLOCK = 1 shl 18

        /** What is still smaller is hardly worth keeping. */
        const val MOST_HALVINGS = 2
        val HEIC_ENCODERS = setOf("image/vnd.android.heic", "video/hevc")
        const val HEIC_TIMEOUT_MS = 10_000L
        val DATE_TIME: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy:MM:dd HH:mm:ss", Locale.ROOT)
        val OFFSET: DateTimeFormatter = DateTimeFormatter.ofPattern("xxx", Locale.ROOT)
    }
}
