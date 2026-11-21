// SPDX-License-Identifier: Apache-2.0
// Core notifications library `:notifications` (app core, not a feature module): the app's one notification listener,
// its filter, the field extraction with the code mask (the driver cleans and cuts) and the send queue coalesced by
// notification key. Notification content lives in RAM only; nothing here writes a file, a preference or a log of it.
plugins {
    id("com.android.library")
}

android {
    namespace = "app.hudcompanion.notifications"
    compileSdk = rootProject.extra["androidSdk"] as Int
    buildToolsVersion = rootProject.extra["androidBuildTools"] as String
    defaultConfig {
        minSdk = rootProject.extra["androidSdk"] as Int
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }
}

// -PtestMinSdk reaches the debug build type only (root build.gradle.kts).
androidComponents.beforeVariants(androidComponents.selector().withBuildType("debug")) {
    it.minSdk = rootProject.extra["androidDebugMinSdk"] as Int
}

dependencies {
    implementation(project(":core")) // SettingsStore, SettingKeys
}
