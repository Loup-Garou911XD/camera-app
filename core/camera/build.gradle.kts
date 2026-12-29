// SPDX-License-Identifier: GPL-3.0-or-later
plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "io.github.loupgarou911xd.camera.core.camera"
}

dependencies {
    api(project(":core:settings"))
    implementation(libs.kotlinx.serialization.json)

    testImplementation(libs.junit)
}
