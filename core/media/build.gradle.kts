// SPDX-License-Identifier: GPL-3.0-or-later
plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "io.github.loupgarou911xd.camera.core.media"
}

dependencies {
    api(project(":core:settings"))

    implementation(libs.androidx.exifinterface)
    implementation(libs.androidx.heifwriter)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.metadata.extractor)

    androidTestImplementation(libs.androidx.test.junit)
    androidTestImplementation(libs.androidx.test.runner)
}
