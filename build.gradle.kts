// SPDX-License-Identifier: GPL-3.0-or-later
import com.android.build.api.dsl.ApplicationExtension
import com.android.build.api.dsl.LibraryExtension
import com.android.build.api.variant.LibraryAndroidComponentsExtension

buildscript {
    dependencies {
        // Sets the Kotlin version used by the Android plugin's built-in Kotlin support.
        classpath(libs.kotlin.gradle.plugin)
    }
}

plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.hilt) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.kotlin.serialization) apply false
    alias(libs.plugins.ksp) apply false
}

val sdkMajor = libs.versions.compileSdk.get().toInt()
val sdkMinor = libs.versions.compileSdkMinor.get().toInt()
val metadataReader = libs.kotlin.metadata
val minSdkVersion = libs.versions.minSdk.get().toInt()

subprojects {
    plugins.withId("com.android.application") {
        extensions.configure<ApplicationExtension> {
            compileSdk {
                version = release(sdkMajor) { minorApiLevel = sdkMinor }
            }
            defaultConfig.minSdk = minSdkVersion
            compileOptions.sourceCompatibility = JavaVersion.VERSION_17
            compileOptions.targetCompatibility = JavaVersion.VERSION_17
        }
    }
    plugins.withId("com.android.library") {
        extensions.configure<LibraryExtension> {
            defaultConfig.testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
            compileSdk {
                version = release(sdkMajor) { minorApiLevel = sdkMinor }
            }
            defaultConfig.minSdk = minSdkVersion
            compileOptions.sourceCompatibility = JavaVersion.VERSION_17
            compileOptions.targetCompatibility = JavaVersion.VERSION_17
        }
    }
    plugins.withId("com.android.library") {
        // A module without device tests would otherwise start an empty run, which crashes.
        val hasDeviceTests = file("src/androidTest").exists()
        extensions.configure<LibraryAndroidComponentsExtension> {
            beforeVariants { it.androidTest.enable = hasDeviceTests }
        }
    }
    plugins.withId("com.google.dagger.hilt.android") {
        // Hilt 2.61 ships a reader that rejects Kotlin 2.5 classes. Remove once Hilt catches up.
        configurations.configureEach { resolutionStrategy.force(metadataReader) }
    }
}
