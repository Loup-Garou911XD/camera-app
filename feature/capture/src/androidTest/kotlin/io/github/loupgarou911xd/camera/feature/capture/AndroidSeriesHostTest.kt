// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.feature.capture

import android.os.ParcelFileDescriptor
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Uses the signals that Android really sends. */
@RunWith(AndroidJUnit4::class)
class AndroidSeriesHostTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val host = AndroidSeriesHost(instrumentation.targetContext)

    private fun shell(command: String) = instrumentation.uiAutomation.executeShellCommand(command).let { output ->
        ParcelFileDescriptor.AutoCloseInputStream(output).use { it.readBytes().decodeToString().trim() }
    }

    @Before
    fun onlyOnAnEmulator() = assumeTrue("A real phone must not get a false temperature", shell("getprop ro.hardware") == "ranchu")

    @After
    fun tearDown() {
        shell("cmd thermalservice reset")
    }

    @Test
    fun heatFollowsAndroid() = runBlocking {
        for ((status, heat) in listOf(0 to Heat.FINE, 2 to Heat.FINE, 3 to Heat.HOT, 4 to Heat.CRITICAL, 5 to Heat.CRITICAL)) {
            shell("cmd thermalservice override-status $status")
            withTimeout(5_000) { host.heat.first { it == heat } }
            assertEquals("Status $status", heat, host.heatNow)
        }
    }
}
