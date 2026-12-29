// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera.core.media

import io.github.loupgarou911xd.camera.core.settings.PrivacyLevel
import java.security.SecureRandom
import java.time.Clock
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Names files without their extension. Private names reveal neither the time nor the kind of file. */
class FileNamer(private val clock: Clock, private val random: () -> String = ::randomName) {
    fun name(privacy: PrivacyLevel, video: Boolean): String = when (privacy) {
        PrivacyLevel.PRIVATE -> random()
        PrivacyLevel.STANDARD -> (if (video) "VID_" else "IMG_") + FORMAT.format(ZonedDateTime.now(clock))
    }

    private companion object {
        val FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss_SSS", Locale.ROOT)
        val secureRandom = SecureRandom()

        fun randomName(): String = ByteArray(8).also(secureRandom::nextBytes)
            .joinToString("") { "%02x".format(Locale.ROOT, it) }
    }
}
