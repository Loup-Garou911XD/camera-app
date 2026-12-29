// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.core.camera

import io.github.loupgarou911xd.camera.core.settings.PixelSize
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DeviceReportTest {
    private val report = Json.parseToJsonElement(
        DeviceReport.toJson(
            device = DeviceInfo("Acme", "One", sdk = 34),
            lenses = listOf(testLens(id = "0"), testLens(id = "7", facing = Facing.FRONT)),
            quirks = listOf(Quirk.ExcludeSize(PixelSize(1280, 720))),
            errors = listOf("DEVICE_ERROR"),
        ),
    ).jsonObject

    @Test
    fun `has only the expected sections`() {
        assertEquals(setOf("device", "lenses", "quirks", "errors"), report.keys)
        assertEquals(setOf("manufacturer", "model", "sdk"), report.getValue("device").jsonObject.keys)
    }

    @Test
    fun `lists every lens`() {
        val text = report.getValue("lenses").jsonArray.map { it.jsonObject.getValue("id").toString() }
        assertEquals(2, text.size)
        assertTrue(text[0].contains("\"0\"") && text[1].contains("\"7\""))
    }

    @Test
    fun `includes quirks and errors`() {
        assertTrue(report.getValue("quirks").toString().contains("1280"))
        assertEquals("DEVICE_ERROR", report.getValue("errors").jsonArray.single().jsonPrimitive.content)
    }
}
