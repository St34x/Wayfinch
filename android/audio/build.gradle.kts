// SPDX-License-Identifier: Apache-2.0
// Audio pipeline (T1.166); empty until then.
plugins {
    id("com.android.library")
}

android {
    namespace = "app.hudcompanion.audio"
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

dependencies {
    // T1.453: the LC3 decoder spike S42 played on the operator's phone (layout V1, 2026-11-02): a prebuilt AAR
    // (Google liblc3, Apache-2.0, JNI class com.mentra.lc3Lib.Lc3Cpp), pinned by version here and by sha256 in
    // gradle/verification-metadata.xml; named only in MentraLc3Native, used behind Lc3Decoder.
    implementation("com.mentraglass:lc3Lib:3.3.0-dev.595")
    // VOICE-VAD-SILERO: ONNX Runtime (MIT, Maven Central, operator ok 2026-11-18) runs the Silero VAD model
    // (src/main/assets/silero_vad.onnx, MIT) behind the speech gate; pinned here and by sha256 in
    // gradle/verification-metadata.xml; named only in SileroOnnx.
    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.22.0")
}

// -PtestMinSdk reaches the debug build type only (root build.gradle.kts).
androidComponents.beforeVariants(androidComponents.selector().withBuildType("debug")) {
    it.minSdk = rootProject.extra["androidDebugMinSdk"] as Int
}
