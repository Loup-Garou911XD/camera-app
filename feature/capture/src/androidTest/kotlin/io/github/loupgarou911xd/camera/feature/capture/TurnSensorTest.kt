// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.feature.capture

import android.content.Context
import android.util.Log
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.loupgarou911xd.camera.core.imaging.turnBetween
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Needs somebody, or scripts/emulator-scene.py, to turn the phone. See docs/devices/emulator.md. */
@RunWith(AndroidJUnit4::class)
class TurnSensorTest {
    @Test
    fun followsATurn() = runBlocking {
        val wanted = InstrumentationRegistry.getArguments().getString("turn")?.toFloat()
        assumeTrue("Only with the argument turn", wanted != null)
        val values = mutableListOf<Turned>()
        withTimeoutOrNull(10_000) {
            turnSensor(ApplicationProvider.getApplicationContext<Context>())!!.collect { values += it }
        }
        val steps = values.zipWithNext()
        val turned = steps.map { (a, b) -> turnBetween(a.attitude.yaw, b.attitude.yaw) }.sum()
        val gapMs = steps.maxOf { (a, b) -> b.timeNs - a.timeNs } / 1e6
        Log.i("TurnSensorTest", "turned $turned degrees, largest gap $gapMs ms")
        assertEquals(wanted!!, turned, 5f)
        assertTrue("$gapMs ms", gapMs < 50)
    }
}
