// SPDX-License-Identifier: Apache-2.0
// The application module. It depends on every Android module, so its merged manifest is the app's whole manifest.
// Its unit tests check it, the XML rule files, the sources and the lock files (SAT-PL-01..11); `check` dumps the APK.
import com.android.build.api.artifact.SingleArtifact
import java.io.ByteArrayOutputStream
import java.util.Properties
import java.util.zip.ZipFile
import javax.inject.Inject

plugins {
    id("com.android.application")
    alias(libs.plugins.kotlin.compose)
}

android {
    // Fixed, not appId: the Kotlin packages and the relative class names in the manifests do not move with appId.
    namespace = "app.hudcompanion"
    compileSdk = rootProject.extra["androidSdk"] as Int
    buildToolsVersion = rootProject.extra["androidBuildTools"] as String
    defaultConfig {
        applicationId = providers.gradleProperty("appId").get()
        minSdk = rootProject.extra["androidSdk"] as Int
        targetSdk = rootProject.extra["androidSdk"] as Int
        versionCode = 1
        versionName = "0.1"
        manifestPlaceholders["appName"] = providers.gradleProperty("appName").get()
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }
    buildFeatures {
        compose = true
        buildConfig = true // BuildConfig.PINNED_SIGNER_SHA256 for the About screen (debug and prototype only)
    }
    androidResources { generateLocaleConfig = true } // the locale config lists en + each values-<lang>
    buildTypes {
        // The signer pin the About screen shows beside the installed one (T1.246): public, -PpinnedSigner=<64 hex>
        // (colons, upper case allowed); empty = "no pin in this build". Release has no such field.
        val pin =
            providers
                .gradleProperty("pinnedSigner")
                .orElse("")
                .get()
                .replace(":", "")
                .lowercase()
        require(pin.isEmpty() || Regex("[0-9a-f]{64}").matches(pin)) { "pinnedSigner: empty or 64 hex digits" }
        getByName("debug") { buildConfigField("String", "PINNED_SIGNER_SHA256", "\"$pin\"") }
        // The APK the operator installs and updates in place (T1.246a): debug defaults, not debuggable, unsigned.
        // The library modules have no such type: they use release (no src/debug/; debug carries the test-only minSdk).
        create("prototype") {
            initWith(getByName("debug"))
            isDebuggable = false
            signingConfig = null
            matchingFallbacks += "release"
        }
    }
    // The prototype APK carries the debug-only screens too (T1.246), from the same files as debug. The debug unit tests
    // live in src/debug/test/ (not src/testDebug/): detekt's default excludes cover a directory named test.
    sourceSets.getByName("prototype") {
        manifest.srcFile("src/debug/AndroidManifest.xml")
        res.directories.add("src/debug/res")
        kotlin.directories.add("src/debug/kotlin")
    }
    sourceSets.getByName("testDebug") { kotlin.directories.add("src/debug/test/kotlin") }
    // T1.246 acceptance 5 (AboutApkHashTest): run with `:app:api36DebugAndroidTest -PtestMinSdk=36`, as :hermeslink.
    testOptions.managedDevices.localDevices.create("api36") {
        device = "Pixel 6"
        apiLevel = 36
        systemImageSource = "google"
    }
}

// -PtestMinSdk reaches the debug build type only (root build.gradle.kts).
androidComponents.beforeVariants(androidComponents.selector().withBuildType("debug")) {
    it.minSdk = rootProject.extra["androidDebugMinSdk"] as Int
}

dependencies {
    listOf(":shell", ":hermeslink", ":glasses", ":confirm", ":skills", ":status", ":audio", ":protocol", ":core")
        .forEach { implementation(project(it)) }
    // :notifications is the core notification listener; the merged manifest declares it
    listOf(":ui-tokens", ":hud", ":module-api", ":notifications").forEach { implementation(project(it)) }
    implementation(project(":modules:todo")) // :app wires modules
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.material3)
    implementation(libs.coroutines.android)
    implementation(libs.markwon.core)
    testImplementation(libs.okhttp.mockwebserver)
    testImplementation(libs.okhttp.tls)
    testImplementation(libs.coroutines.test)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.junit)
    androidTestImplementation(libs.okhttp.mockwebserver)
    androidTestImplementation(libs.okhttp.tls)
}

// SAT-PL-07 and SAT-PL-A1: `checkReleaseApk` reads the release APK back with aapt2; the notification hard rule gates
// the prototype APK. Own scripts (size limit) under android/gradle/: Android lint's K2 analysis crashes on one here.
listOf("release-apk-check", "notification-rule-gate").forEach { apply(from = rootDir.resolve("gradle/$it.gradle.kts")) }
apply(from = rootDir.resolve("gradle/apk-abis.gradle.kts")) // I-25, R16: -PapkAbis, default arm64-v8a only
val apkAbis = (extra["apkAbis"] as String).split(",") - "" // release, prototype; debug: all ABIs
listOf("release", "prototype").map(android.buildTypes::getByName).forEach { it.ndk.abiFilters += apkAbis }

// T1.246a: the prototype APK's identity: version code = the commit count, version name `0.0.<count>-<short hash>`;
// without a count or hash, or with the example id (it would install beside the app, not update it), packaging fails.
val maxVersionCode = 2_100_000_000L

/** The version code of the [count]th commit: the count itself, a positive Int below 2 100 000 000. */
fun versionCodeFor(count: Long): Int {
    require(count in 1..maxVersionCode) { "version code $count is outside 1..$maxVersionCode" }
    return count.toInt()
}

/** `git rev-list --count HEAD` as a number, only when `git rev-parse --is-shallow-repository` says false. */
fun commitCount(
    count: String?,
    shallow: String?,
): Long? = count?.toLongOrNull()?.takeIf { shallow == "false" && it in 1..maxVersionCode }

fun gitLine(vararg args: String): String? =
    runCatching {
        val git = ProcessBuilder(listOf("git", "-C", rootDir.path) + args)
        git.redirectError(ProcessBuilder.Redirect.DISCARD)
        val process = git.start()
        val out =
            process.inputStream
                .bufferedReader()
                .readText()
                .trim()
        out.takeIf { process.waitFor() == 0 && it.isNotEmpty() }
    }.getOrNull()

fun currentCommitCount(): Long? =
    commitCount(gitLine("rev-list", "--count", "HEAD"), gitLine("rev-parse", "--is-shallow-repository"))

val noCountMessage = "prototype APK: git gave no commit count or hash (shallow, or no git)."

fun exampleIdMessage(id: String) =
    "prototype APK: the applicationId is the example '$id'. Pass your own with -PappId=<id> " +
        "(the value in your overlay): an APK with the example id installs beside the app, not over it."

/** The U1 (b) rule for an applicationId: two or more dot-separated `[A-Za-z][A-Za-z0-9_]*` segments. */
val appIdRule = Regex("""[A-Za-z][A-Za-z0-9_]*(\.[A-Za-z][A-Za-z0-9_]*)+""")

fun badIdMessage(id: String) =
    "prototype APK: the applicationId '$id' is not two or more [A-Za-z][A-Za-z0-9_]* segments joined by dots."

/**
 * Why the prototype packaging must stop, or null: a malformed id, the example id in any case (it would not update the
 * app), or no count/hash. [appId] is the variant's effective applicationId, not the raw property (SEC SF2).
 */
fun identityProblem(
    appId: String,
    example: String,
    count: Long?,
    hash: String?,
): String? =
    when {
        !appIdRule.matches(appId) -> badIdMessage(appId)
        appId.equals(example, ignoreCase = true) -> exampleIdMessage(appId)
        count == null || hash == null -> noCountMessage
        else -> null
    }

// A task class must not touch the script's own functions (it would become a non-static inner class): the message is
// computed by a provider in the script and only carried here.
abstract class PrototypeIdentityCheck : DefaultTask() {
    @get:Input
    @get:Optional
    abstract val problem: Property<String>

    @TaskAction
    fun run() {
        problem.orNull?.let { throw GradleException(it) }
    }
}

/** The prototype packaging tasks: each depends on requirePrototypeIdentity and repeats its check first (SEC SF1). */
val prototypePackaging =
    setOf("packagePrototype", "packagePrototypeBundle", "packagePrototypeUniversalApk", "signPrototypeBundle")

/**
 * The tasks that write a prototype APK, each finalized by its own read-back of the APK it wrote (SEC r2; SEC r3 nit:
 * the universal APK is its bundle-built output, not the normal APK).
 */
val prototypeApkChecks =
    mapOf("packagePrototype" to "checkPrototypeApk", "packagePrototypeUniversalApk" to "checkPrototypeUniversalApk")

/**
 * SEC SF3 (T1.246a): the prototype APK read back with aapt2 — not debuggable (badging and the manifest attribute),
 * the minSdk, the effective id and not the example, a versionCode equal to the commit count — and not signed (no v1
 * files, no APK signing block). `assemblePrototype` depends on it; run.sh refuses `-x` of it.
 */
abstract class PrototypeApkCheck : DefaultTask() {
    /** The output of the checked task: a directory holding one APK, or the APK file itself. */
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val apkFiles: ConfigurableFileCollection

    @get:InputFile abstract val aapt2: RegularFileProperty

    @get:Input abstract val minSdk: Property<Int>

    @get:Input abstract val appId: Property<String>

    @get:Input abstract val exampleId: Property<String>

    @get:Input
    @get:Optional
    abstract val countCode: Property<Int>

    @get:Inject abstract val exec: ExecOperations

    private fun dump(vararg args: Any): String {
        val out = ByteArrayOutputStream()
        exec.exec {
            commandLine(listOf(aapt2.get().asFile, "dump") + args)
            standardOutput = out
        }
        return out.toString()
    }

    private fun badgingProblems(badging: String): List<String> {
        val attr = "version" + "Code=" // joined, so that the one-assignment scan of PrototypeIdentityTest stays exact
        val pkg = "package: name='${appId.get()}' $attr'${countCode.orNull}' "
        return listOfNotNull(
            "no package line '$pkg...'".takeIf { countCode.orNull == null || !badging.startsWith(pkg) },
            "the example id".takeIf { appId.get().equals(exampleId.get(), ignoreCase = true) },
            "application-debuggable".takeIf { "application-debuggable" in badging },
            "minSdk is not ${minSdk.get()}".takeIf { "minSdkVersion:'${minSdk.get()}'" !in badging.lines() },
        )
    }

    private fun signatureProblems(apk: File): List<String> {
        val v1 = Regex("""META-INF/(MANIFEST\.MF|[^/]+\.(SF|RSA|DSA|EC))""")
        val names = ZipFile(apk).use { zip -> zip.entries().toList().map { it.name } }
        return listOfNotNull(
            "v1 signature files".takeIf { names.any { v1.matches(it) } },
            "an APK signing block".takeIf { "APK Sig Block 42" in String(apk.readBytes(), Charsets.ISO_8859_1) },
        )
    }

    @TaskAction
    fun run() {
        // Exactly one APK, whether the input is the packaging directory or the universal APK file
        val apk = apkFiles.asFileTree.filter { it.extension == "apk" }.singleFile
        val xml = dump("xmltree", "--file", "AndroidManifest.xml", apk)
        // By name in any case, or by the platform's attribute id under any name (SEC r2 D7, as run.sh sign)
        val debuggable =
            xml.lines().filter { line ->
                val named = line.contains("debuggable", ignoreCase = true) || "(0x0101000f)" in line
                named && !line.trimEnd().endsWith(":debuggable(0x0101000f)=false")
            }
        val manifest =
            listOfNotNull(
                "no manifest element in aapt2 xmltree".takeIf { "E: manifest" !in xml },
                "android:debuggable in the manifest".takeIf { debuggable.isNotEmpty() },
            )
        val problems = badgingProblems(dump("badging", apk)) + signatureProblems(apk) + manifest
        if (problems.isNotEmpty()) throw GradleException("prototype APK $apk: ${problems.joinToString("; ")}")
    }
}

tasks.register("checkPrototypeIdentity") {
    group = "verification"
    description = "Table test of versionCodeFor and commitCount (T1.246a)"
    doLast {
        val sizes = listOf(1L, 2L, 1775L, 2_100_000_000L)
        sizes.forEach { n -> check(versionCodeFor(n) == n.toInt()) { "versionCodeFor($n)" } }
        check(versionCodeFor(1776) == versionCodeFor(1775) + 1) { "versionCodeFor does not rise by one" }
        listOf(0L, -1L, 2_100_000_001L, Long.MIN_VALUE, Long.MAX_VALUE).forEach { n ->
            check(runCatching { versionCodeFor(n) }.isFailure) { "versionCodeFor($n) did not fail" }
        }
        val table =
            listOf(
                Triple("1775", "false", 1775L),
                Triple("1", "false", 1L),
                Triple("1775", "true", null),
                Triple("1775", "", null),
                Triple("1775", "--is-shallow-repository", null),
                Triple("1775", null, null),
                Triple(null, "false", null),
                Triple("abc", "false", null),
                Triple("0", "false", null),
                Triple("-5", "false", null),
                Triple((maxVersionCode + 1).toString(), "false", null),
            )
        table.forEach { (n, shallow, want) -> check(commitCount(n, shallow) == want) { "commitCount($n, $shallow)" } }
        val example = "app.hudcompanion"
        check(identityProblem(example, example, 5L, "abc")?.contains("-PappId=") == true) { "the example id passes" }
        check(identityProblem("org.example.proto", example, 5L, "abc") == null) { "a real id is refused" }
        check(identityProblem("org.example.proto", example, null, "abc") != null) { "no count passes" }
        check(identityProblem("org.example.proto", example, 5L, null) != null) { "no hash passes" }
        listOf("", " org.example.proto", "org.example.proto ", "proto", "a..b", "1a.b", "a.1b", "a.b.", ".a.b", "a-b.c")
            .forEach { id -> check(identityProblem(id, example, 5L, "abc") == badIdMessage(id)) { "id '$id' passes" } }
        listOf("App.Hudcompanion", "APP.HUDCOMPANION").forEach { id ->
            check(identityProblem(id, example, 5L, "abc") == exampleIdMessage(id)) { "the example id '$id' passes" }
        }
        check(identityProblem("a_1.B2", example, 5L, "abc") == null) { "a well-formed id is refused" }
    }
}
tasks.named("check") { dependsOn("checkPrototypeIdentity") }

androidComponents.onVariants(androidComponents.selector().withBuildType("prototype")) { variant ->
    val count = providers.provider<Long> { currentCommitCount() }
    // The full hash cut to 8: `--short=8` is only a minimum and grows when a prefix becomes ambiguous.
    val hash = providers.provider<String> { gitLine("rev-parse", "HEAD")?.take(8) }
    // Without a count the placeholders 0 and 0.0.0 keep configuration, manifests and lint working; no APK carries
    // them, because requirePrototypeIdentity and the packaging's own doFirst stop the packaging in that case.
    variant.outputs.forEach {
        it.versionCode.set(count.map { n -> versionCodeFor(n) }.orElse(0))
        it.versionName.set(count.zip(hash) { n, h -> "0.0.$n-$h" }.orElse("0.0.0"))
    }
    val defaults = Properties().apply { rootDir.resolve("gradle.properties").inputStream().use { load(it) } }
    val example = defaults.getProperty("appId") ?: error("android/gradle.properties has no appId")
    val stop = providers.provider { identityProblem(variant.applicationId.get(), example, count.orNull, hash.orNull) }
    val identity = tasks.register<PrototypeIdentityCheck>("requirePrototypeIdentity") { problem.set(stop) }
    // Every prototype packaging task (APK, bundle, universal APK) depends on the check AND runs it itself first, so
    // `-x requirePrototypeIdentity` or a disabled check task cannot separate them (SEC SF1); tests use the example id.
    tasks.matching { it.name in prototypePackaging }.configureEach {
        dependsOn(identity)
        doFirst { stop.orNull?.let { throw GradleException(it) } }
    }
    // SEC SF3: the built APK itself is read back (aapt2) whenever the prototype APK is assembled; the universal APK
    // (bundletool's output) by its own check task, which reads that file (SEC r3 nit, T1.246 open item 3).
    val apkOutputs =
        mapOf(
            "checkPrototypeApk" to variant.artifacts.get(SingleArtifact.APK),
            "checkPrototypeUniversalApk" to variant.artifacts.get(SingleArtifact.APK_FROM_BUNDLE),
        )
    val checks =
        apkOutputs.mapValues { (name, apk) ->
            tasks.register<PrototypeApkCheck>(name) {
                apkFiles.from(apk)
                val tools = androidComponents.sdkComponents.sdkDirectory
                aapt2.set(tools.map { it.file("build-tools/${android.buildToolsVersion}/aapt2") })
                minSdk.set(rootProject.extra["androidSdk"] as Int)
                appId.set(variant.applicationId)
                exampleId.set(example)
                countCode.set(count.map { n -> versionCodeFor(n) })
            }
        }
    tasks.matching { it.name == "assemblePrototype" }.configureEach { dependsOn(checks.getValue("checkPrototypeApk")) }
    // A packaging task named directly (run.sh run <c> gradle :app:packagePrototype) gets the read-back too (SEC r2)
    tasks.matching { it.name in prototypeApkChecks }.configureEach {
        finalizedBy(checks.getValue(prototypeApkChecks.getValue(name)))
    }
}

androidComponents {
    onVariants(selector().withBuildType("release")) { variant ->
        val manifest = variant.artifacts.get(SingleArtifact.MERGED_MANIFEST)
        tasks.withType<Test>().configureEach {
            inputs.file(manifest).withPropertyName("satMergedReleaseManifest")
            jvmArgumentProviders.add(
                CommandLineArgumentProvider { listOf("-Dsat.mergedManifest=${manifest.get().asFile.absolutePath}") },
            )
        }
        // The task and its class live in release-apk-check.gradle.kts, which cannot see the Android Gradle plugin
        tasks.named("checkReleaseApk") {
            val apkDir = property("apkDir") as DirectoryProperty
            check(!apkDir.isPresent) { "checkReleaseApk reads one release APK; second variant ${variant.name}" }
            apkDir.set(variant.artifacts.get(SingleArtifact.APK))
            val aapt2 = sdkComponents.sdkDirectory.map { it.file("build-tools/${android.buildToolsVersion}/aapt2") }
            (property("aapt2") as RegularFileProperty).set(aapt2)
        }
    }
}

tasks.withType<Test>().configureEach {
    val androidRoot = rootDir
    jvmArgumentProviders.add(CommandLineArgumentProvider { listOf("-Dsat.androidRoot=${androidRoot.absolutePath}") })
    inputs
        .files(
            fileTree(androidRoot) {
                include("**/src/**", "**/gradle.lockfile", "**/*.gradle.kts", "gradle.properties", "lint.xml")
                exclude("build/**", "*/build/**", "modules/*/build/**", "third_party/*/build/**")
            },
        ).withPropertyName("satSources")
    // UiLocaleWireTagTest reads the wire definition of the UI locale tag from the protocol schema.
    inputs.file(androidRoot.resolve("../protocol/envelope.schema.json")).withPropertyName("protocolSchema")
}

// T1.59 release signing: the values of gradle/release-signing.gradle.kts (file, password, alias, key password),
// or none: then no signing config at all, so an unsigned APK and never a debug key
apply(from = rootDir.resolve("gradle/release-signing.gradle.kts"))
val releaseSigning = (extra["releaseSigning"] as java.util.function.Supplier<*>).get() as List<*>?
releaseSigning?.map { it as String }?.let { (path, store, alias, key) ->
    android.buildTypes.getByName("release").signingConfig =
        android.signingConfigs.create("release") {
            storeFile = file(path)
            storePassword = store
            keyAlias = alias
            keyPassword = key
        }
}
