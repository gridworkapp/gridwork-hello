// How your plugin's code is compiled. The plugin API and Compose are "compileOnly": they are NOT
// packed into your plugin, the app supplies them when it runs. You can't add other libraries,
// because only your own classes are packed. The packaging tasks are in gradle/packaging.gradle.kts.
plugins {
    id("com.android.library")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    // Only used by the Android build. It doesn't need to match your own package.
    namespace = "plugin.build"
    compileSdk = 35
    buildToolsVersion = "35.0.1"
    defaultConfig { minSdk = 29 }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
    kotlinOptions { jvmTarget = "11" }
    buildFeatures { compose = true }
}

dependencies {
    // GridWork's plugin API (package com.gridwork.plugin).
    compileOnly(files("../libs/plugin-api.jar"))
    compileOnly(platform("androidx.compose:compose-bom:2024.09.00"))
    compileOnly("androidx.compose.ui:ui")
    compileOnly("androidx.compose.foundation:foundation")
    compileOnly("androidx.compose.runtime:runtime")

    // For the tests on your computer only (the Compose compiler wants the runtime there too).
    testImplementation("junit:junit:4.13.2")
    testImplementation(platform("androidx.compose:compose-bom:2024.09.00"))
    testImplementation("androidx.compose.runtime:runtime")
}

// Where the packaging tasks find the Android SDK and its android.jar.
extra["sdkDirectory"] = provider { androidComponents.sdkComponents.sdkDirectory.get() }
extra["bootClasspath"] = provider { androidComponents.sdkComponents.bootClasspath.get() }
extra["buildToolsVersion"] = android.buildToolsVersion
apply(from = rootProject.file("gradle/packaging.gradle.kts"))
