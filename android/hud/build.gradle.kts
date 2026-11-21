// SPDX-License-Identifier: Apache-2.0
plugins {
    alias(libs.plugins.kotlin.jvm)
}

dependencies {
    // Pure to pure, inward; its tests read the module fixtures (the compositor that used it went in T1.451).
    implementation(project(":module-api"))
    testImplementation(testFixtures(project(":module-api")))
}
