// SPDX-License-Identifier: GPL-3.0-or-later
pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode = RepositoriesMode.FAIL_ON_PROJECT_REPOS
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "camera-app"

include(
    ":app",
    ":core:camera",
    ":core:imaging",
    ":core:media",
    ":core:settings",
    ":core:ui",
    ":feature:capture",
    ":feature:scan",
    ":feature:settings",
)
