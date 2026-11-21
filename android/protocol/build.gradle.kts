// SPDX-License-Identifier: Apache-2.0
plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
}

dependencies {
    // The public API exposes Json, JsonObject and KSerializer (the generated Envelope and the codec results).
    api(libs.kotlinx.serialization.json)
}

// The golden frames of the protocol contract (T1.03), the schema and its README (the limits and message-type tables
// the codec tables are checked against) are the test input; the tests read them through these properties, and a
// changed file reruns the tests.
val protocolDir = rootDir.resolve("../protocol")

tasks.withType<Test>().configureEach {
    inputs.dir(protocolDir.resolve("fixtures")).withPropertyName("protocolFixtures")
    inputs.file(protocolDir.resolve("envelope.schema.json")).withPropertyName("protocolSchema")
    inputs.file(protocolDir.resolve("README.md")).withPropertyName("protocolReadme")
    systemProperty("protocol.fixtures", protocolDir.resolve("fixtures").absolutePath)
    systemProperty("protocol.schema", protocolDir.resolve("envelope.schema.json").absolutePath)
    systemProperty("protocol.readme", protocolDir.resolve("README.md").absolutePath)
}
