// SPDX-License-Identifier: Apache-2.0
// Glasses session and the BLE driver (items 9 and 10).
plugins {
    id("com.android.library")
}

android {
    namespace = "app.hudcompanion.glasses"
    compileSdk = rootProject.extra["androidSdk"] as Int
    buildToolsVersion = rootProject.extra["androidBuildTools"] as String
    defaultConfig {
        minSdk = rootProject.extra["androidSdk"] as Int
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }
    // The tests run the vendored driver on the JVM: android.jar methods return defaults instead of throwing.
    testOptions {
        unitTests.isReturnDefaultValues = true
        // Run with `:glasses:api36DebugAndroidTest -PtestMinSdk=36`, as :hermeslink and :app (the API 37 image crash-loops).
        managedDevices.localDevices.create("api36") {
            device = "Pixel 6"
            apiLevel = 36
            systemImageSource = "google"
        }
    }
}

dependencies {
    implementation(project(":protocol"))
    implementation(project(":hud"))
    implementation(project(":input"))
    implementation(project(":core"))
    implementation(project(":notifications")) // the send queue and its sink interface (port/GlassesNotifications)
    implementation(project(":third_party:g2-driver"))
    implementation(libs.coroutines.android)
    testImplementation(libs.archunit)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.junit)
}

// SAT-DT-89-03: the bytecode rule (PageCallBytecodeTest) reads the main classes of every module. Each Android or
// Kotlin JVM module adds its main class directory (as the Kotlin compile task writes it) and that task; the test
// fails when a listed directory holds no class, so a moved output directory cannot pass vacuously.
val mainClassDirs = mutableListOf<Triple<String, String, File>>()
val androidClasses = "build/intermediates/built_in_kotlinc/debug/compileDebugKotlin/classes"
rootProject.subprojects.forEach { module ->
    listOf("com.android.application", "com.android.library").forEach { id ->
        module.pluginManager.withPlugin(id) {
            mainClassDirs += Triple(module.path, "${module.path}:compileDebugKotlin", module.file(androidClasses))
        }
    }
    module.pluginManager.withPlugin("org.jetbrains.kotlin.jvm") {
        mainClassDirs += Triple(module.path, "${module.path}:compileKotlin", module.file("build/classes/kotlin/main"))
    }
}
tasks.withType<Test>().configureEach {
    dependsOn(provider { mainClassDirs.map { it.second } })
    inputs.files(provider { mainClassDirs.map { it.third } }).withPropertyName("mainClassDirs")
    jvmArgumentProviders +=
        CommandLineArgumentProvider {
            listOf("-Dsat.mainClassDirs=" + mainClassDirs.joinToString("|") { "${it.first}=${it.third}" })
        }
}

// -PtestMinSdk reaches the debug build type only (root build.gradle.kts).
androidComponents.beforeVariants(androidComponents.selector().withBuildType("debug")) {
    it.minSdk = rootProject.extra["androidDebugMinSdk"] as Int
}
