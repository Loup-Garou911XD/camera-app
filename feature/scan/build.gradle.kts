// SPDX-License-Identifier: GPL-3.0-or-later
plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "io.github.loupgarou911xd.camera.feature.scan"
}

dependencies {
    implementation(libs.zxing.cpp) {
        // Used by a single function that this app does not call.
        exclude(group = "androidx.camera")
    }

    testImplementation(libs.junit)

    androidTestImplementation(libs.androidx.test.junit)
    androidTestImplementation(libs.androidx.test.runner)
}
