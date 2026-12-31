// SPDX-License-Identifier: GPL-3.0-or-later
plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.hilt)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.ksp)
}

android {
    namespace = "io.github.loupgarou911xd.camera.feature.capture"

    buildFeatures {
        compose = true
    }

    // Lets the tests create the file handle that recording is given.
    testOptions.unitTests.isReturnDefaultValues = true
}

dependencies {
    implementation(project(":core:camera"))
    implementation(project(":core:imaging"))
    implementation(project(":core:media"))
    implementation(project(":core:ui"))
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.core)
    implementation(libs.androidx.hilt.viewmodel)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.hilt.android)
    ksp(libs.hilt.compiler)

    testImplementation(testFixtures(project(":core:camera")))
    testImplementation(testFixtures(project(":core:imaging")))
    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)

    debugImplementation(libs.androidx.compose.ui.test.manifest)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.test.junit)
    androidTestImplementation(libs.androidx.test.rules)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(testFixtures(project(":core:camera")))
    androidTestImplementation(testFixtures(project(":core:imaging")))
}
