// SPDX-License-Identifier: Apache-2.0
// The `todo` module (T1.264a): the local list, its sealed store, the revocation wipe, two glances and the card widget.
// Pure Kotlin: the host passes the Keystore sealer and the app-private directory (T1.264b), so no Android type here.
plugins {
    alias(libs.plugins.kotlin.jvm)
}

dependencies {
    implementation(project(":module-api")) // the only project edge (T1.108 row 2); `:app` registers the wipe hook
    testImplementation(testFixtures(project(":module-api")))
}

// The backup-rules test (SAT-DT-264-02) reads the app's manifest and rule files; the boundary test reads this module's
// main sources (SAT-DT-264-04).
val appMain = rootDir.resolve("app/src/main")
tasks.withType<Test>().configureEach {
    inputs.files(appMain.resolve("AndroidManifest.xml"), appMain.resolve("res/xml")).withPropertyName("appBackupRules")
    systemProperty("todo.appMain", appMain.absolutePath)
    systemProperty("todo.mainSources", file("src/main/kotlin").absolutePath)
}
