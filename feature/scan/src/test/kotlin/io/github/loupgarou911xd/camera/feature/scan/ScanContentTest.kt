// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.feature.scan

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScanContentTest {
    private fun web(raw: String) = ScanContent.parse(raw) as ScanContent.Web

    private fun assertText(raw: String) =
        assertTrue("$raw must not be offered as a link", ScanContent.parse(raw) is ScanContent.Text)

    @Test
    fun `web addresses can be opened`() {
        assertEquals(ScanContent.Web("https://example.org/a?b=c#d", "https://example.org/a?b=c#d", "example.org"), web("https://example.org/a?b=c#d"))
        assertEquals("example.org", web("HTTP://Example.ORG:8080").asciiHost)
        // Android only finds a browser if the first part is in lower case.
        assertEquals("http://Example.ORG:8080/A", web("HTTP://Example.ORG:8080/A").url)
        assertEquals("HTTP://Example.ORG:8080/A", web("HTTP://Example.ORG:8080/A").raw)
        assertEquals("[2001:db8::1]", web("http://[2001:db8::1]:80/").asciiHost)
        assertEquals("https://example.org", web(" https://example.org\n").url)
    }

    @Test
    fun `everything else is only text`() {
        for (raw in listOf(
            "javascript:alert(1)", "intent://scan/#Intent;end", "file:///sdcard/x", "tel:112", "hello", "",
            "https:example.org", "https://", "https:///path", "https://user@/", "data:text/html,x", "see https://example.org",
        )) assertText(raw)
    }

    @Test
    fun `host is the one that would really be visited`() {
        assertEquals("evil.example", web("https://bank.example@evil.example/").asciiHost)
        assertEquals("evil.example", web("https://bank.example:pw@evil.example:443/@bank.example").asciiHost)
        // Browsers read a backslash as a slash, others do not.
        assertText("https://evil.example\\@bank.example/")
    }

    @Test
    fun `lookalike host shows its plain form`() {
        assertEquals("xn--80ak6aa92e.com", web("https://\u0430\u0440\u0440\u04CF\u0435.com/").asciiHost)
    }

    @Test
    fun `hidden characters become visible and block opening`() {
        val content = ScanContent.parse("https://example.org/\u202Egpj.exe")
        assertTrue(content is ScanContent.Text)
        assertEquals("https://example.org/\\u202Egpj.exe", content.display)
        assertEquals("a\\u0007b\\u200Bc\\u2066", ScanContent.parse("a\u0007b\u200Bc\u2066").display)
    }

    @Test
    fun `line breaks and other languages stay readable`() {
        val card = "BEGIN:VCARD\r\nFN:\u0905\u092D\u093F\tX\r\nEND:VCARD"
        assertEquals("BEGIN:VCARD\nFN:\u0905\u092D\u093F\tX\nEND:VCARD", ScanContent.parse(card).display)
    }

    @Test
    fun `copying keeps the code exactly as it was`() {
        val long = "x".repeat(6_999) + "\u200B"
        val content = ScanContent.parse(long)
        assertEquals(long, content.raw)
        assertFalse(content.display == long)
    }
}
