// SPDX-License-Identifier: GPL-3.0-or-later
import com.android.build.api.dsl.ApplicationExtension
import com.android.build.api.dsl.LibraryExtension

buildscript {
    dependencies {
        // Sets the Kotlin version used by the Android plugin's built-in Kotlin support.
        classpath(libs.kotlin.gradle.plugin)
    }
}

plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.kotlin.compose) apply false
}

val compileSdkVersion = libs.versions.compileSdk.get().toInt()
val compileSdkMinor = libs.versions.compileSdkMinor.get().toInt()
val minSdkVersion = libs.versions.minSdk.get().toInt()

subprojects {
    plugins.withId("com.android.application") {
        extensions.configure<ApplicationExtension> {
            compileSdk {
                version = release(compileSdkVersion) { minorApiLevel = compileSdkMinor }
            }
            defaultConfig.minSdk = minSdkVersion
            compileOptions.sourceCompatibility = JavaVersion.VERSION_17
            compileOptions.targetCompatibility = JavaVersion.VERSION_17
        }
    }
    plugins.withId("com.android.library") {
        extensions.configure<LibraryExtension> {
            compileSdk {
                version = release(compileSdkVersion) { minorApiLevel = compileSdkMinor }
            }
            defaultConfig.minSdk = minSdkVersion
            compileOptions.sourceCompatibility = JavaVersion.VERSION_17
            compileOptions.targetCompatibility = JavaVersion.VERSION_17
        }
    }
}
