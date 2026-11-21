// SPDX-License-Identifier: Apache-2.0
// Applied by app/build.gradle.kts (split out for the 400-line limit, T1.246): the task class of `checkReleaseApk`,
// part of `check`. A script plugin sees neither the Android Gradle plugin's classes nor the caller's functions and
// classes, so this file uses the Gradle API only. The release variant block of app/build.gradle.kts sets `apkDir` and
// `aapt2` by property name (`property("apkDir")`, `property("aapt2")`): keep those two names.
import java.io.ByteArrayOutputStream
import java.util.zip.ZipFile
import javax.inject.Inject

/**
 * SAT-PL-07: the release APK is not debuggable and keeps the release minSdk (the test-only override never reaches it),
 * read from the APK itself with `aapt2 dump badging`.
 */
abstract class ReleaseApkCheck : DefaultTask() {
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val apkDir: DirectoryProperty

    @get:InputFile abstract val aapt2: RegularFileProperty

    @get:Input abstract val minSdk: Property<Int>

    @get:Inject abstract val exec: ExecOperations

    @TaskAction
    fun run() {
        val apk =
            apkDir
                .get()
                .asFile
                .walk()
                .single { it.extension == "apk" }
        val out = ByteArrayOutputStream()
        exec.exec {
            commandLine(aapt2.get().asFile, "dump", "badging", apk)
            standardOutput = out
        }
        val badging = out.toString()
        if (!badging.startsWith("package: name=")) throw GradleException("aapt2 printed no badging for $apk")
        if ("application-debuggable" in badging) throw GradleException("SAT-PL-07: the release APK is debuggable")
        if ("minSdkVersion:'${minSdk.get()}'" !in badging.lines()) {
            throw GradleException("SAT-PL-07: the release APK's minSdk is not ${minSdk.get()}")
        }
        // SAT-PL-A1 (T1.246): nothing of src/debug/ in the release APK, by the strings of its dex files and resources
        val needles =
            listOf("app/hudcompanion/debug/", "about_export_logs", "logexport", "proto_title", "PrototypeActivity")
        val leaks =
            ZipFile(apk).use { zip ->
                val parts = zip.entries().toList().filter { it.name.endsWith(".dex") || it.name == "resources.arsc" }
                parts.flatMap { entry ->
                    val text = String(zip.getInputStream(entry).readBytes(), Charsets.ISO_8859_1)
                    needles.filter { it in text }
                }
            }
        if (leaks.isNotEmpty()) throw GradleException("SAT-PL-A1: the release APK holds debug-only strings: $leaks")
    }
}

val releaseApkCheck =
    tasks.register<ReleaseApkCheck>("checkReleaseApk") { minSdk.set(rootProject.extra["androidSdk"] as Int) }
tasks.named("check") { dependsOn(releaseApkCheck) }
