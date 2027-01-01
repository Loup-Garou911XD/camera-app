// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.feature.capture

import android.Manifest
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageFormat
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.media.ExifInterface
import android.media.Image
import android.media.ImageReader
import android.media.ImageWriter
import android.media.MediaMetadataRetriever
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import io.github.loupgarou911xd.camera.core.camera.CameraEngine
import io.github.loupgarou911xd.camera.core.camera.CaptureControls
import io.github.loupgarou911xd.camera.core.camera.CaptureMode
import io.github.loupgarou911xd.camera.core.camera.CapturedFrame
import io.github.loupgarou911xd.camera.core.camera.EngineState
import io.github.loupgarou911xd.camera.core.camera.FlashMode
import io.github.loupgarou911xd.camera.core.camera.ImageData
import io.github.loupgarou911xd.camera.core.camera.LensCapabilities
import io.github.loupgarou911xd.camera.core.camera.ManualControls
import io.github.loupgarou911xd.camera.core.camera.PreviewTarget
import io.github.loupgarou911xd.camera.core.camera.QuirkRegistry
import io.github.loupgarou911xd.camera.core.camera.StillRequest
import io.github.loupgarou911xd.camera.core.camera.camera2.Camera2Engine
import io.github.loupgarou911xd.camera.core.camera.focalPixels
import io.github.loupgarou911xd.camera.core.imaging.Attitude
import io.github.loupgarou911xd.camera.core.imaging.Turns
import io.github.loupgarou911xd.camera.core.imaging.turnBetween
import io.github.loupgarou911xd.camera.core.media.AndroidDngWriter
import io.github.loupgarou911xd.camera.core.media.AndroidImageEncoder
import io.github.loupgarou911xd.camera.core.media.CacheStorage
import io.github.loupgarou911xd.camera.core.media.FileNamer
import io.github.loupgarou911xd.camera.core.media.PendingVideoSaver
import io.github.loupgarou911xd.camera.core.media.QueuedPhotoSaver
import io.github.loupgarou911xd.camera.core.settings.AppSettings
import io.github.loupgarou911xd.camera.core.settings.PixelSize
import io.github.loupgarou911xd.camera.core.settings.PrivacyLevel
import io.github.loupgarou911xd.camera.core.settings.SettingsRepository
import io.github.loupgarou911xd.camera.core.settings.StillFormat
import java.io.File
import java.nio.ByteBuffer
import java.text.SimpleDateFormat
import java.time.Clock
import java.util.Locale
import java.util.UUID
import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.sqrt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Panoramas with the real camera, joining and files. The emulator's camera shows a house that does not follow a turn,
 * so usually the turn is made up, and each photo gets a drawn picture of the moment
 * the camera took it.
 */
@RunWith(AndroidJUnit4::class)
class PanoramaOnCameraTest {
    @get:Rule
    val permission: GrantPermissionRule = GrantPermissionRule.grant(Manifest.permission.CAMERA)

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val folder = File(context.cacheDir, "panorama-${UUID.randomUUID()}")
    private val scope = CoroutineScope(Dispatchers.Default)
    private val readers = mutableListOf<ImageReader>()
    private val real = Camera2Engine(context, QuirkRegistry.Default)
    private val settings = object : SettingsRepository {
        override val settings = MutableStateFlow(AppSettings())
        override suspend fun update(change: (AppSettings) -> AppSettings) = settings.update(change)
    }

    /** What the camera says about the photos of a turn and about all others, and the picture of each turn. */
    private val turned = mutableListOf<TotalCaptureResult>()
    private var ordinary: TotalCaptureResult? = null


    @Volatile
    private var lastShotMs = 0L

    /** Gives the photos of a turn another picture. Null where the camera's own are joined. */
    private var change: ChangedPhotos? = null
    private val engine = object : CameraEngine by real {
        override val lenses = MutableStateFlow<List<LensCapabilities>>(emptyList())

        @Volatile
        var controls = CaptureControls()
            private set

        override fun update(controls: CaptureControls, owner: Any?) {
            this.controls = controls
            real.update(controls, owner)
        }

        override suspend fun capture(request: StillRequest): CapturedFrame {
            val isTurn = viewModel!!.panorama.isRunning
            val frame = real.capture(request)
            if (isTurn) turned += frame.result!! else ordinary = frame.result
            lastShotMs = SystemClock.elapsedRealtime()
            val change = change?.takeIf { isTurn } ?: return frame
            return frame.use { change.instead(it) }
        }
    }
    private val person = Person()
    private var turning: Flow<Turned>? = person.motion
    private val host = object : SeriesHost by AndroidSeriesHost(context) {
        override val turning get() = this@PanoramaOnCameraTest.turning
    }
    private var viewModel: CaptureViewModel? = null

    @Before
    fun setUp() {
        scope.launch {
            real.previewSize.filterNotNull().collect { size ->
                val reader = ImageReader.newInstance(size.width, size.height, ImageFormat.PRIVATE, 3)
                reader.setOnImageAvailableListener({ it.acquireLatestImage()?.close() }, Handler(Looper.getMainLooper()))
                synchronized(readers) { readers += reader }
                real.attachPreview(PreviewTarget(reader.surface, size))
            }
        }
    }

    /** [change] is what the test tells the app about the lenses. The app itself has no such switch. */
    private suspend fun open(change: (LensCapabilities) -> LensCapabilities = { it }): LensCapabilities {
        engine.lenses.value = withTimeout(10_000) { real.lenses.first { it.isNotEmpty() } }.map(change)
        val storage = CacheStorage(folder)
        val namer = FileNamer(Clock.systemDefaultZone())
        val encoder = AndroidImageEncoder(context)
        val nowhere = object : LocationSource {
            override suspend fun current() = null
        }
        withContext(Dispatchers.Main) {
            viewModel = CaptureViewModel(
                engine, QueuedPhotoSaver(scope, encoder, storage, namer, AndroidDngWriter()),
                PendingVideoSaver(scope, storage, namer, { Long.MAX_VALUE }), settings, nowhere, { false }, encoder, host,
            ).also { it.onStart() }
        }
        scope.launch { viewModel!!.state.collect {} }
        ready()
        return state.lens!!
    }

    @After
    fun tearDown() {
        runBlocking {
            withContext(Dispatchers.Main) {
                viewModel?.onStop()
                viewModel?.viewModelScope?.cancel()
            }
            real.close()
        }
        real.release()
        scope.cancel()
        readers.forEach { it.close() }
        change?.close()
        folder.deleteRecursively()
    }

    private val state get() = viewModel!!.state.value

    private suspend fun until(what: String, timeoutMs: Long = 15_000, condition: () -> Boolean) {
        val end = SystemClock.elapsedRealtime() + timeoutMs
        while (!condition()) {
            assertTrue("$what did not happen: $state", SystemClock.elapsedRealtime() < end)
            delay(10)
        }
    }

    private suspend fun ready() = until("Ready") {
        state.shutterEnabled && !state.isOccupied && real.state.value == EngineState.Previewing
    }

    private suspend fun press() = withContext(Dispatchers.Main) { viewModel!!.onShutter() }

    private suspend fun choose(mode: CaptureMode) {
        withContext(Dispatchers.Main) { viewModel!!.onMode(mode) }
        until("$mode") { state.mode == mode }
        delay(200)
        ready()
    }

    /** From the press to the file. */
    private suspend fun turn(): File {
        val before = folder.list().orEmpty().toSet()
        val shots = state.shots.size
        press()
        until("The turn") { state.panorama.isRunning }
        until("Its end", 60_000) { !state.panorama.isRunning }
        until("The photo", 30_000) { state.shots.size > shots }
        Log.i("PanoramaOnCamera", "saved ${SystemClock.elapsedRealtime() - lastShotMs} ms after the last of ${turned.size} photos")
        (state.message as? CaptureMessage.Note)?.let { throw AssertionError(context.getString(it.text)) }
        assertNull(state.message)
        return folder.listFiles()!!.single { it.name !in before }
    }

    private class Hold(val name: String, val roll: Float, val deviceRotation: Int)

    @Test
    fun aTurnBecomesAWidePhotoInEveryFormatAndPrivacyLevel() = runBlocking {
        val lens = open()
        assumeTrue("Not offered", state.panorama.isOffered)
        val drawn = DrawnPhotos(lens, person).also { change = it }
        withContext(Dispatchers.Main) {
            viewModel!!.onZoom(2f)
            viewModel!!.onFlash(FlashMode.ON)
        }
        choose(CaptureMode.PANORAMA)

        var round = 0
        for (format in StillFormat.entries) for (privacy in PrivacyLevel.entries) {
            val side = if (round % 2 == 0) 1 else -1
            val hold = HOLDS[round % HOLDS.size]
            val name = "$format, $privacy, ${hold.name}, ${if (side > 0) "right" else "left"}"
            round++
            settings.update { it.copy(format = format, privacy = privacy) }
            delay(200)
            ready()
            turned.clear()
            withContext(Dispatchers.Main) { viewModel!!.onDeviceRotation(hold.deviceRotation) }
            person.getReady(yaw = if (side > 0) LEFT_END else RIGHT_END, roll = hold.roll, side)
            val pressed = System.currentTimeMillis()
            val file = turn()
            Log.i("PanoramaOnCamera", "$name: ${turned.size} photos, ${file.length() shr 10} kB")
            assertAllAlike(name)
            val picture = BitmapFactory.decodeFile(file.path)
            assertNotNull(name, picture)
            drawn.turns.check(name, picture)
            assertDetails(name, file, privacy, pressed)
            file.delete()
        }
        everythingElseWorksAsBefore()
    }

    /** One exposure, set by hand, without zoom or flash although the user had chosen both. */
    private fun assertAllAlike(name: String) {
        assertEquals(name, 1, turned.map { it[CaptureResult.SENSOR_EXPOSURE_TIME] to it[CaptureResult.SENSOR_SENSITIVITY] }.toSet().size)
        for (photo in turned.map { it.request }) {
            assertEquals(name, CaptureRequest.CONTROL_AE_MODE_OFF, photo[CaptureRequest.CONTROL_AE_MODE])
            assertEquals(name, true, photo[CaptureRequest.CONTROL_AWB_LOCK])
            assertEquals(name, 1f, photo[CaptureRequest.CONTROL_ZOOM_RATIO])
            assertNotEquals(name, CaptureRequest.FLASH_MODE_SINGLE, photo[CaptureRequest.FLASH_MODE])
        }
    }

    private fun assertDetails(name: String, file: File, privacy: PrivacyLevel, pressed: Long) {
        val exif = ExifInterface(file.path)
        val orientation = exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_UNDEFINED)
        assertTrue(name, orientation in setOf(ExifInterface.ORIENTATION_UNDEFINED, ExifInterface.ORIENTATION_NORMAL))
        if (privacy == PrivacyLevel.PRIVATE) {
            for (detail in DETAILS) assertNull("$name: $detail", exif.getAttribute(detail))
            assertTrue("$name: ${file.name}", file.name.substringBefore('.').matches(Regex("[0-9a-f]{16}")))
        } else {
            val used = turned.first()
            assertEquals(name, used[CaptureResult.SENSOR_SENSITIVITY], exif.getAttributeInt(ExifInterface.TAG_ISO_SPEED_RATINGS, 0))
            assertEquals(name, used[CaptureResult.SENSOR_EXPOSURE_TIME]!! / 1e9, exif.getAttributeDouble(ExifInterface.TAG_EXPOSURE_TIME, 0.0), 1e-4)
            val taken = SimpleDateFormat("yyyy:MM:dd HH:mm:ss", Locale.ROOT).parse(exif.getAttribute(ExifInterface.TAG_DATETIME)!!)!!
            assertTrue("$name: $taken is not when the shutter was pressed", taken.time - pressed in -1_000L..3_000L)
        }
    }

    /** The camera is automatic again, and the zoom and flash of the user are back. */
    private suspend fun everythingElseWorksAsBefore() {
        settings.update { it.copy(format = StillFormat.JPEG, privacy = PrivacyLevel.PRIVATE) }
        for (mode in listOf(CaptureMode.PHOTO, CaptureMode.PRO)) {
            choose(mode)
            val shots = state.shots.size
            press()
            until("A photo in $mode") { state.shots.size > shots }
            assertNull("$mode", state.message)
            val photo = ordinary!!.request
            assertEquals("$mode", CaptureRequest.CONTROL_AE_MODE_ON_ALWAYS_FLASH, photo[CaptureRequest.CONTROL_AE_MODE])
            assertNotEquals("$mode", true, photo[CaptureRequest.CONTROL_AE_LOCK])
            assertEquals("$mode", CaptureRequest.CONTROL_AWB_MODE_AUTO, photo[CaptureRequest.CONTROL_AWB_MODE])
            assertNotEquals("$mode", true, photo[CaptureRequest.CONTROL_AWB_LOCK])
            assertNotEquals("$mode", CaptureRequest.CONTROL_AF_MODE_OFF, photo[CaptureRequest.CONTROL_AF_MODE])
            assertEquals("$mode", 2f, photo[CaptureRequest.CONTROL_ZOOM_RATIO])
        }
        choose(CaptureMode.VIDEO)
        assertEquals(ManualControls(), engine.controls.manual)
        assertEquals(2f, engine.controls.zoom)
        val shots = state.shots.size
        press()
        until("A clip") { state.isRecording }
        delay(1_500)
        press()
        until("Its file") { state.shots.size > shots }
        val clip = folder.listFiles()!!.single { it.extension == "mp4" }
        val length = MediaMetadataRetriever().run {
            setDataSource(clip.path)
            extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)!!.toInt().also { release() }
        }
        assertTrue("$length ms", length > 500)
    }

    /**
     * With the camera's own pictures and the phone's own sensors, in the room that scripts/emulator-scene.py draws
     * and turns. See docs/devices/emulator.md.
     */
    @Test
    fun theRoomIsSeenWholeAndInOrder() = runBlocking {
        val count = InstrumentationRegistry.getArguments().getString("turns")?.toInt()
        assumeTrue("Only with the argument turns", count != null)
        turning = turnSensor(context)
        open { lens ->
            if (lens.manualSensor) return@open lens
            // Such a camera does not tell that it holds its exposure, and its angle of view is wrong.
            change = BesideTheMiddle(lens.turnSize!!)
            lens.copy(
                canLockExposure = true, canLockWhiteBalance = true,
                sensorWidthMm = (lens.focalLengthMm * lens.turnSize!!.width / BesideTheMiddle.FOCAL).toFloat(),
                sensorHeightMm = (lens.focalLengthMm * lens.turnSize!!.height / BesideTheMiddle.FOCAL).toFloat(),
            )
        }
        choose(CaptureMode.PANORAMA)
        val out = File(context.getExternalFilesDir(null), "panorama").apply { mkdirs() }
        repeat(count!!) { round ->
            turned.clear()
            restAfterATurn()
            val file = turn()
            file.copyTo(File(out, "room-$round.jpg"), overwrite = true)
            checkRoom("Turn $round", BitmapFactory.decodeFile(file.path))
        }
    }

    /** The script turns to and fro with rests in between. At the start of a rest, there is time for the press. */
    private suspend fun restAfterATurn() = withTimeout(90_000) {
        var last: Turned? = null
        var hasMoved = false
        var stillSince = 0L
        turnSensor(context)!!.first { now ->
            val moved = last?.let { abs(turnBetween(it.attitude.yaw, now.attitude.yaw)) } ?: 0f
            if (last == null || moved > 0.3f) {
                hasMoved = hasMoved || last != null
                last = now
                stillSince = now.timeNs
            }
            hasMoved && now.timeNs - stillSince > 1_000_000_000
        }
    }

    /** The posts of the room are 10 degrees apart, and its horizon is yellow. */
    private fun checkRoom(name: String, picture: Bitmap) {
        val posts = picture.darkColumns(darkest = 60)
        val steps = posts.zipWithNext { a, b -> b - a }
        val step = steps.average()
        val degrees = picture.width / step * 10
        Log.i("PanoramaOnCamera", "$name: ${picture.width} by ${picture.height}, ${posts.size} posts, $degrees degrees")
        assertTrue("$name: $degrees degrees", degrees >= 170)
        assertTrue("$name: $steps", steps.all { abs(it - step) < step / 20 })
        picture.checkLevel(name, step / 10) { it.red > 130 && it.green > 100 && it.blue < 90 }
    }

    /**
     * Somebody who turns evenly with the phone not quite level, and slower when told to. The turn begins a moment
     * after the first photo.
     */
    private inner class Person {
        private val past = ArrayDeque<Turned>()
        private var yaw = 0f
        private var roll = 0f
        private var side = 0

        @Synchronized
        fun getReady(yaw: Float, roll: Float, side: Int) {
            past.clear()
            this.yaw = yaw
            this.roll = roll
            this.side = side
        }

        val motion = flow {
            while (true) {
                emit(next())
                delay(10)
            }
        }

        @Synchronized
        private fun next(): Turned {
            val now = SystemClock.elapsedRealtimeNanos()
            val seconds = past.lastOrNull()?.let { (now - it.timeNs) / 1e9f } ?: 0f
            val advice = viewModel!!.state.value.panorama.advice
            val speed = if (advice == null || advice.covered == 0f) 0f else if (advice.hint == Hint.SLOWER) 3f else 7f
            yaw += side * speed * seconds
            return Turned(Attitude.of(yaw, PITCH, roll + LEAN), now).also { past += it }
        }

        /** How the phone was held, or is held as soon as the time has come. */
        suspend fun at(timeNs: Long): Attitude {
            while (true) {
                synchronized(this) { past.firstOrNull { it.timeNs >= timeNs } }?.let { return it.attitude }
                delay(5)
            }
        }
    }

    /** Puts other pictures into photos, as images of the kind a camera delivers. */
    private abstract class ChangedPhotos(protected val size: PixelSize) {
        private val reader = ImageReader.newInstance(size.width, size.height, ImageFormat.YUV_420_888, 4)
        private val writer = ImageWriter.newInstance(reader.surface, 2, ImageFormat.YUV_420_888)

        /** Brightness and both colours, which have half the size, row by row. */
        protected abstract suspend fun picture(frame: CapturedFrame): List<ByteArray>

        suspend fun instead(frame: CapturedFrame): CapturedFrame = withContext(Dispatchers.Default) {
            val picture = picture(frame)
            val image = writer.dequeueInputImage()
            image.planes.forEachIndexed { i, plane -> fill(plane, if (i == 0) size.width else size.width / 2, picture[i]) }
            writer.queueInputImage(image)
            var received = reader.acquireNextImage()
            while (received == null) {
                delay(5)
                received = reader.acquireNextImage()
            }
            CapturedFrame(
                ImageData.Yuv(received, received::close), null, frame.rotationDegrees, frame.mirrored, frame.result,
                frame.startedNs, frame.exposureNs,
            )
        }

        private fun fill(plane: Image.Plane, width: Int, from: ByteArray) {
            val line = ByteArray((width - 1) * plane.pixelStride + 1)
            for (row in 0 until from.size / width) {
                val into = plane.buffer.duplicate().apply { position(row * plane.rowStride) }
                // The other colour can lie in between and must stay.
                into.duplicate().get(line)
                for (x in 0 until width) line[x * plane.pixelStride] = from[row * width + x]
                into.put(line)
            }
        }

        fun close() {
            writer.close()
            reader.close()
        }
    }

    /** Draws what [person] would have photographed. */
    private class DrawnPhotos(private val lens: LensCapabilities, private val person: Person) : ChangedPhotos(lens.turnSize!!) {
        val turns = Turns(
            size.width / SCALE, size.height / SCALE,
            viewDegrees = Math.toDegrees(2 * atan(size.width / 2.0 / lens.focalPixels(size))),
        )

        override suspend fun picture(frame: CapturedFrame): List<ByteArray> {
            val held = person.at(frame.startedNs!! + frame.exposureNs!! / 2)
            val small = turns.shot(held.leaned(lens.sensorOrientation.toFloat()), darkCorners = 0.1)
            val half = turns.width / 2
            return listOf(
                enlarged(Plane(small.y, turns.width, turns.height, small.yStride, 1)),
                enlarged(Plane(small.u, half, turns.height / 2, small.uvStride, small.uvPixelStride)),
                enlarged(Plane(small.v, half, turns.height / 2, small.uvStride, small.uvPixelStride)),
            )
        }

        /** Drawing at full size takes too long. */
        private fun enlarged(small: Plane): ByteArray {
            val width = small.width * SCALE
            return ByteArray(width * small.height * SCALE) {
                small.at((it % width + 0.5f) / SCALE - 0.5f, (it / width + 0.5f) / SCALE - 0.5f)
            }
        }
    }

    /**
     * The emulator puts its camera a little beside the middle of an all-round picture, as if it were painted on a ball.
     * So nearby things are bent, which no lens does. This gives the photo from the middle.
     */
    private class BesideTheMiddle(size: PixelSize) : ChangedPhotos(size) {
        override suspend fun picture(frame: CapturedFrame): List<ByteArray> =
            (frame.photo as ImageData.Yuv).planes.mapIndexed { i, plane ->
                val by = if (i == 0) 1 else 2
                seen(Plane(plane.buffer, size.width / by, size.height / by, plane.rowStride, plane.pixelStride), FOCAL / by)
            }

        private fun seen(from: Plane, focal: Double): ByteArray {
            val middleX = (from.width - 1) / 2.0
            val middleY = (from.height - 1) / 2.0
            return ByteArray(from.width * from.height) {
                val right = (it % from.width - middleX) / focal
                val up = (middleY - it / from.width) / focal
                // The place on the ball with a radius of 1, and from there back to where the camera saw it.
                val ahead = 1 / sqrt(right * right + up * up + 1)
                val scale = focal / ahead
                from.at((middleX + (right * ahead - RIGHT) * scale).toFloat(), (middleY - (up * ahead - UP) * scale).toFloat())
            }
        }

        companion object {
            /** The focal length in pixels, and where the camera is in the directions of a stored picture. Measured. */
            const val FOCAL = 961.6
            const val RIGHT = 0.030
            const val UP = 0.060
        }
    }

    private class Plane(private val data: ByteBuffer, val width: Int, val height: Int, private val stride: Int, private val pixelStride: Int) {
        /** In between pixels, a mixture of the nearest four. */
        fun at(x: Float, y: Float): Byte {
            val inX = x.coerceIn(0f, width - 1.001f)
            val inY = y.coerceIn(0f, height - 1.001f)
            val left = inX.toInt()
            val top = inY.toInt()
            fun value(column: Int, row: Int) = data.get(row * stride + column * pixelStride).toInt() and 0xFF
            val above = value(left, top) + (value(left + 1, top) - value(left, top)) * (inX - left)
            val below = value(left, top + 1) + (value(left + 1, top + 1) - value(left, top + 1)) * (inX - left)
            return (above + (below - above) * (inY - top) + 0.5f).toInt().toByte()
        }
    }

    /** Every post is there once, in its order and at its place, and the level line is level. */
    private fun Turns.check(name: String, picture: Bitmap) {
        val found = picture.darkColumns(darkest = 42)
        assertTrue("$name: posts at $found", found.size >= 8)
        // The distances between the posts differ, so only one place fits.
        val best = (0..posts.size - found.size).map { first -> Line.through(posts.subList(first, first + found.size), found) }
            .minBy { it.worst }
        val degrees = picture.width / best.slope
        Log.i(
            "PanoramaOnCamera",
            "$name: ${picture.width} by ${picture.height}, $degrees degrees, ${found.size} posts off by at most ${best.worst / best.slope} degrees",
        )
        assertTrue("$name: $degrees degrees", degrees >= 170)
        assertTrue("$name: posts off by ${best.worst / best.slope} degrees", best.worst / best.slope < 0.5)
        picture.checkLevel(name, best.slope) { it.green > 200 }
    }

    /** The horizon is a straight, level line of one colour. */
    private fun Bitmap.checkLevel(name: String, pixelsPerDegree: Double, isLine: (Int) -> Boolean) {
        val places = (0 until width step 40).mapNotNull { x ->
            (0 until height).filter { isLine(getPixel(x, it)) }.takeIf { it.isNotEmpty() }?.let { x.toDouble() to it.average() }
        }
        assertTrue("$name: horizon in ${places.size} places", places.size > width / 40 * 0.9)
        val line = Line.through(places.map { it.first }, places.map { it.second })
        val tilt = Math.toDegrees(atan(line.slope))
        Log.i("PanoramaOnCamera", "$name: horizon leans $tilt degrees and is off by at most ${line.worst} pixels")
        assertTrue("$name: horizon leans $tilt degrees", abs(tilt) < 0.5)
        assertTrue("$name: horizon off by ${line.worst} pixels", line.worst < pixelsPerDegree / 4)
    }

    /** The straight line that fits best, and how far the worst point is off it. */
    private class Line(val slope: Double, val worst: Double) {
        companion object {
            fun through(x: List<Double>, y: List<Double>): Line {
                val mx = x.average()
                val my = y.average()
                val slope = x.indices.sumOf { (x[it] - mx) * (y[it] - my) } / x.sumOf { (it - mx) * (it - mx) }
                return Line(slope, x.indices.maxOf { abs(y[it] - my - slope * (x[it] - mx)) })
            }
        }
    }

    /** The middle of each group of columns that are dark from top to bottom, without those at the ends. */
    private fun Bitmap.darkColumns(darkest: Int): List<Double> {
        val dark = IntArray(width)
        val rows = (height / 50 until height step height / 50).toList()
        val line = IntArray(width)
        for (row in rows) {
            getPixels(line, 0, width, 0, row, width, 1)
            for (x in 0 until width) if (line[x].green < darkest) dark[x]++
        }
        val posts = mutableListOf<Double>()
        var from = -1
        for (x in 0..width) {
            val isDark = x < width && dark[x] > rows.size * 0.8
            if (isDark && from < 0) from = x
            if (!isDark && from >= 0) {
                if (from > 0 && x < width && x - from > 3) posts += (from + x - 1) / 2.0
                from = -1
            }
        }
        return posts
    }

    private val Int.red get() = this shr 16 and 0xFF
    private val Int.green get() = this shr 8 and 0xFF
    private val Int.blue get() = this and 0xFF

    private companion object {
        /** So much smaller the photos are drawn. */
        const val SCALE = 8

        /** Between these, the drawn room has posts everywhere. */
        const val LEFT_END = -145f
        const val RIGHT_END = -15f
        const val PITCH = 1.5f
        const val LEAN = 1f

        val HOLDS = listOf(Hold("upright", 0f, 0), Hold("upright", 0f, 0), Hold("on its left", -90f, 270), Hold("on its right", 90f, 90))
        val DETAILS = listOf(
            ExifInterface.TAG_DATETIME, ExifInterface.TAG_DATETIME_ORIGINAL, ExifInterface.TAG_MAKE, ExifInterface.TAG_MODEL,
            ExifInterface.TAG_ISO_SPEED_RATINGS, ExifInterface.TAG_EXPOSURE_TIME, ExifInterface.TAG_F_NUMBER,
            ExifInterface.TAG_FOCAL_LENGTH, ExifInterface.TAG_GPS_LATITUDE, ExifInterface.TAG_SOFTWARE, ExifInterface.TAG_USER_COMMENT,
        )
    }
}
