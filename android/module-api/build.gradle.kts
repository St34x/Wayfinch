// SPDX-License-Identifier: Apache-2.0
plugins {
    alias(libs.plugins.kotlin.jvm)
    `java-test-fixtures` // FakeModuleHost and the docs/modules.md generator; no library beyond the module's own
}

// docs/modules.md is generated from the manifests of the modules registered as ServiceLoader services of
// app.hudcompanion.moduleapi.Module. generateModulesDoc writes it; checkModulesDoc (part of `check`) and the freshness
// test of :module-api:test fail while it is stale. One rule for both build modes (T1.427): a full build takes the
// folders android/modules/<id>/ with a build script (the ones settings.gradle.kts includes as :modules:<id>) as
// moduleIds and puts each on the :module-api test runtime classpath, which the generator runs from too (main, the
// testFixtures jar and the modules; not exported, so no consumer of testFixtures(project(":module-api")) gets them);
// one that registers no module fails the generator and the test. A -PjvmOnly=true build includes no module, so it
// passes no id, adds no project and cannot judge the page: checkModulesDoc is off, generateModulesDoc refuses, the test
// skips the comparisons with the page.
val modulesDoc = rootDir.resolve("../docs/modules.md")
val modulesDir = rootDir.resolve("modules")
val jvmOnly = providers.gradleProperty("jvmOnly").orNull == "true"
val moduleIds =
    if (jvmOnly) {
        emptyList<String>()
    } else {
        modulesDir
            .listFiles { dir -> File(dir, "build.gradle.kts").isFile }
            .orEmpty()
            .map { it.name }
            .sorted()
    }

// A module depends on :module-api's main, so this adds no task cycle.
dependencies { moduleIds.forEach { "testRuntimeOnly"(project(":modules:$it")) } }

val generatorClasspath = configurations.getByName("testRuntimeClasspath")

fun JavaExec.modulesDocGenerator(mode: String) {
    group = "documentation"
    classpath = generatorClasspath
    mainClass = "app.hudcompanion.moduleapi.docs.GenerateModulesDocKt"
    args(mode, modulesDoc.path, "--modules", moduleIds.joinToString(","))
}

val generateModulesDoc by tasks.registering(JavaExec::class) {
    description = "Writes docs/modules.md from the module manifests (full build only)"
    modulesDocGenerator("--write")
    outputs.file(modulesDoc).withPropertyName("modulesDoc")
    if (jvmOnly) {
        doFirst { throw GradleException("generateModulesDoc needs the full build: -PjvmOnly=true includes no module") }
    }
}

val checkModulesDoc by tasks.registering(JavaExec::class) {
    description = "Fails when docs/modules.md differs from what the module manifests generate (full build only)"
    modulesDocGenerator("--check")
    enabled = !jvmOnly
}

tasks.named("check") { dependsOn(checkModulesDoc) }

tasks.withType<Test>().configureEach {
    // The page is an input of the test and the output of generateModulesDoc: a build that runs both writes it first.
    mustRunAfter(generateModulesDoc)
    inputs.file(modulesDoc).withPropertyName("modulesDoc")
    inputs.property("moduleIds", moduleIds)
    inputs.property("modulesFullBuild", !jvmOnly)
    systemProperty("modules.doc", modulesDoc.absolutePath)
    systemProperty("modules.ids", moduleIds.joinToString(","))
    systemProperty("modules.dir", modulesDir.absolutePath)
    systemProperty("modules.fullBuild", (!jvmOnly).toString())
}
