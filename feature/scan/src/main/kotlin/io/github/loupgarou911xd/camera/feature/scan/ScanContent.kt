// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.feature.scan

import java.net.IDN

/** What a scanned code says, and whether it may be opened. Codes are untrusted input. */
sealed interface ScanContent {
    /** For the screen: characters that could hide or reorder text are written out. */
    val display: String

    /** For copying: exactly what the code contained. */
    val raw: String

    /**
     * [url] is for opening: its scheme is in lower case, because Android finds no browser otherwise.
     * [asciiHost] is the server that would really be visited, without lookalike letters.
     */
    data class Web(override val display: String, val url: String, val asciiHost: String) : ScanContent {
        override val raw get() = display
    }

    data class Text(override val display: String, override val raw: String) : ScanContent

    companion object {
        private val WEB = Regex("https?://([^/?#]+).*", RegexOption.IGNORE_CASE)
        private val PORT = Regex(":\\d*$")

        fun parse(raw: String): ScanContent {
            val url = raw.trim()
            val host = webHost(url) ?: return Text(reveal(raw), raw)
            return Web(url, url.substringBefore(':').lowercase() + ":" + url.substringAfter(':'), host)
        }

        private fun webHost(url: String): String? {
            // Programs disagree on what a backslash or a hidden character means in an address.
            if (url.any { it == '\\' || it.isWhitespace() } || url.codePoints().anyMatch(::isHidden)) return null
            val authority = WEB.matchEntire(url)?.groupValues?.get(1) ?: return null
            val host = authority.substringAfterLast('@').replace(PORT, "")
            if (host.startsWith("[") && host.endsWith("]")) return host.lowercase()
            return try {
                IDN.toASCII(host, IDN.ALLOW_UNASSIGNED).lowercase().ifEmpty { null }
            } catch (_: IllegalArgumentException) {
                null
            }
        }

        private fun reveal(raw: String) = buildString {
            raw.replace("\r\n", "\n").codePoints().forEach { code ->
                val isReadable = code == '\n'.code || code == '\t'.code || code == ZWNJ || code == ZWJ
                if (isReadable || !isHidden(code)) {
                    appendCodePoint(code)
                } else {
                    Character.toChars(code).forEach { append("\\u%04X".format(it.code)) }
                }
            }
        }

        private fun isHidden(code: Int) = when (Character.getType(code).toByte()) {
            Character.CONTROL, Character.FORMAT, Character.LINE_SEPARATOR, Character.PARAGRAPH_SEPARATOR,
            Character.SURROGATE, Character.PRIVATE_USE, Character.UNASSIGNED,
            -> true

            else -> false
        }

        // Several languages and many emoji need these two to be written correctly.
        private const val ZWNJ = 0x200C
        private const val ZWJ = 0x200D
    }
}
