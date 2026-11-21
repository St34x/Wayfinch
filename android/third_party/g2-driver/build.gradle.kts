// SPDX-License-Identifier: Apache-2.0
// Vendored G2 driver (provenance and modification log: UPSTREAM.md). An Android library that compiles the five
// vendored files together with the host shims listed in UPSTREAM.md "Host shims".
import com.android.build.api.artifact.SingleArtifact
import org.jetbrains.kotlin.gradle.dsl.ExplicitApiMode
import org.jetbrains.kotlin.gradle.dsl.KotlinAndroidProjectExtension

plugins {
    id("com.android.library")
}

android {
    namespace = "app.hudcompanion.g2driver"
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
    // The notification JSON test needs the platform org.json (a stub in the unit-test android.jar): run it with
    // `:third_party:g2-driver:api36DebugAndroidTest -PtestMinSdk=36`, as :glasses (the API 37 image crash-loops).
    testOptions {
        managedDevices.localDevices.create("api36") {
            device = "Pixel 6"
            apiLevel = 36
            systemImageSource = "google"
        }
    }
    // Lint fails the build (abortOnError stays true). The baseline holds only the findings in the vendored upstream
    // source (sgcs/G2.kt, not ours to fix: its first is MissingPermission at a GATT call); shim files have no entry,
    // so any new finding there fails. Regenerate: UPSTREAM.md, "Lint baseline".
    lint {
        baseline = file("lint-baseline.xml")
    }
}

// Explicit API mode (root build.gradle.kts) is switched off here: the vendored files are upstream code with implicit
// visibility, which this module keeps byte-for-byte apart from the hunks logged in UPSTREAM.md.
extensions.configure<KotlinAndroidProjectExtension>("kotlin") { explicitApi = ExplicitApiMode.Disabled }

dependencies {
    implementation(project(":protocol")) // splitUtf8: the code point cut of the notification fields
    implementation(libs.coroutines.android)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.junit)
}

// MergedManifestTest reads the merged release manifest of this library (same wiring as the SAT tests of :app).
androidComponents {
    onVariants(selector().withBuildType("release")) { variant ->
        val manifest = variant.artifacts.get(SingleArtifact.MERGED_MANIFEST)
        tasks.withType<Test>().configureEach {
            inputs.file(manifest).withPropertyName("mergedReleaseManifest")
            jvmArgumentProviders.add(
                CommandLineArgumentProvider {
                    listOf(
                        "-Dg2driver.mergedManifest=${manifest.get().asFile.absolutePath}",
                    )
                },
            )
        }
    }
}

// -PtestMinSdk reaches the debug build type only (root build.gradle.kts).
androidComponents.beforeVariants(androidComponents.selector().withBuildType("debug")) {
    it.minSdk = rootProject.extra["androidDebugMinSdk"] as Int
}
