// SPDX-License-Identifier: GPL-3.0-or-later
plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "io.github.loupgarou911xd.camera.core.media"
}

dependencies {
    api(project(":core:settings"))

    testImplementation(libs.junit)
    testImplementation(libs.metadata.extractor)
}
