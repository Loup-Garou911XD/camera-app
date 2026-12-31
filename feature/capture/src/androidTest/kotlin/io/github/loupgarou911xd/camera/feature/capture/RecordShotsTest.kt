// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.feature.capture

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.ImageFormat
import android.media.Image
import android.media.ImageReader
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.loupgarou911xd.camera.core.camera.CaptureMode
import io.github.loupgarou911xd.camera.core.camera.CapturedFrame
import io.github.loupgarou911xd.camera.core.camera.EngineState
import io.github.loupgarou911xd.camera.core.camera.ImageData
import io.github.loupgarou911xd.camera.core.camera.ManualControls
import io.github.loupgarou911xd.camera.core.camera.ManualExposure
import io.github.loupgarou911xd.camera.core.camera.PreviewTarget
import io.github.loupgarou911xd.camera.core.camera.QuirkRegistry
import io.github.loupgarou911xd.camera.core.camera.SessionConfig
import io.github.loupgarou911xd.camera.core.camera.StillRequest
import io.github.loupgarou911xd.camera.core.camera.WhiteBalance
import io.github.loupgarou911xd.camera.core.camera.camera2.Camera2Engine
import io.github.loupgarou911xd.camera.core.settings.PixelSize
import io.github.loupgarou911xd.camera.core.settings.StillFormat
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Keeps the single shots of a night photo, and an ordinary photo of the same scene, so that merging can be tuned
 * on a computer with `RealShotsTest`. Runs only by name with `-e nightShots <name>`, and `-e lyingStill true` for
 * a phone that lies still. The files stay in this test app's own folder.
 */
@RunWith(AndroidJUnit4::class)
class RecordShotsTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val scope = CoroutineScope(Dispatchers.Default)
    private val readers = mutableListOf<ImageReader>()
    private var engine: Camera2Engine? = null

    /** Some phones let only their owner give permissions, so this one is asked for instead of taken. */
    @Before
    fun setUp() {
        if (InstrumentationRegistry.getArguments().getString("nightShots") == null) return
        assertEquals(
            "Allow the camera for this test app in Android's settings first",
            PackageManager.PERMISSION_GRANTED,
            context.checkSelfPermission(Manifest.permission.CAMERA),
        )
    }

    @After
    fun tearDown() {
        engine?.let {
            runBlocking { it.close() }
            it.release()
        }
        scope.cancel()
        readers.forEach { it.close() }
    }

    private fun attach(size: PixelSize) {
        val reader = ImageReader.newInstance(size.width, size.height, ImageFormat.PRIVATE, 3)
        reader.setOnImageAvailableListener({ it.acquireLatestImage()?.close() }, Handler(Looper.getMainLooper()))
        readers += reader
        engine!!.attachPreview(PreviewTarget(reader.surface, size))
    }

    @Test
    fun record() = runBlocking {
        val arguments = InstrumentationRegistry.getArguments()
        val name = arguments.getString("nightShots")
        assumeTrue("Only on request", name != null)
        val folder = File(context.getExternalFilesDir(null), "night/${name!!}")
        assertTrue("There are shots with this name already", folder.mkdirs())
        val engine = Camera2Engine(context, QuirkRegistry.Default).also { engine = it }
        scope.launch { engine.previewSize.filterNotNull().collect(::attach) }
        val lens = engine.lenses.first { it.isNotEmpty() }.first()
        assumeTrue("Cannot merge", lens.canMerge)

        engine.open(SessionConfig(lens.id, CaptureMode.PHOTO, StillFormat.JPEG, video = null, forMerging = true))
        assertTrue(engine.uncompressed.value)
        val readings = withTimeout(15_000) {
            engine.state.first { it == EngineState.Previewing }
            // Brightness, colour and focus need time to settle in the dark.
            delay(3_000)
            engine.readings.filterNotNull().first()
        }
        val plan = NightPlanner.plan(readings, isStill = arguments.getString("lyingStill") == "true", lens)!!
        // The emulator's scene is always bright, so there the exposure is given: `-e iso 100 -e shutterUs 60`.
        val iso = arguments.getString("iso")?.toInt() ?: plan.exposure.iso
        val shutterNs = arguments.getString("shutterUs")?.let { it.toLong() * 1_000 } ?: plan.exposure.shutterNs
        val fixed = ManualControls(ManualExposure(iso, shutterNs), readings.focusDioptres, WhiteBalance.Locked)
        var number = 0
        withTimeout(60_000) {
            engine.captureContinuously(StillRequest(0, fixed, plain = true)).take(plan.shots).collect { frame ->
                frame.use {
                    val image = (it.photo as ImageData.Yuv).image
                    write(image, File(folder, "shot%02d.yuv".format(number)))
                    if (number++ == 0) File(folder, "about.txt").writeText(about(it, image, plan))
                }
            }
        }
        assertEquals(plan.shots, number)

        engine.open(SessionConfig(lens.id, CaptureMode.PHOTO, StillFormat.JPEG, video = null))
        withTimeout(30_000) {
            engine.state.first { it == EngineState.Previewing }
            delay(3_000)
            engine.capture(StillRequest(0)).use { File(folder, "ordinary.jpg").writeBytes((it.photo as ImageData.Jpeg).bytes) }
        }
        Log.i("RecordShots", "$number shots and an ordinary photo are saved")
        Unit
    }

    private fun about(frame: CapturedFrame, image: Image, plan: NightPlan) = """
        width=${image.width}
        height=${image.height}
        rotation=${frame.rotationDegrees}
        iso=${plan.exposure.iso}
        shutterNs=${plan.exposure.shutterNs}
        gain=${plan.gain}
        mostGain=${plan.mostGain}
    """.trimIndent()

    /** All of the brightness, then all of U, then all of V, without gaps. */
    private fun write(image: Image, file: File) = FileOutputStream(file).channel.use { out ->
        val (y, u, v) = image.planes
        write(y, image.width, image.height, out)
        write(u, image.width / 2, image.height / 2, out)
        write(v, image.width / 2, image.height / 2, out)
    }

    private fun write(plane: Image.Plane, width: Int, height: Int, out: FileChannel) {
        val row = ByteArray((width - 1) * plane.pixelStride + 1)
        val packed = ByteBuffer.allocate(width * height)
        val from = plane.buffer.duplicate()
        for (line in 0 until height) {
            from.position(line * plane.rowStride)
            from.get(row)
            for (x in 0 until width) packed.put(row[x * plane.pixelStride])
        }
        packed.flip()
        while (packed.hasRemaining()) out.write(packed)
    }
}
