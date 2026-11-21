// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.sat

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File
import java.nio.file.Files

/**
 * T1.246a. The identity of the APK the operator updates in place: one `applicationId` from the one `appId` property
 * (U1), a version code that rises by itself (U2: the wiring here; the table of `versionCodeFor` is the Gradle task
 * `checkPrototypeIdentity` of `app/build.gradle.kts`), no signing material in the tree (U3). The scans read the build
 * script and the properties as text; every rule has planted negatives that must be reported.
 */
class PrototypeIdentityTest {
    private val spikeId = "app.hudcompanion.spike.g2text"
    private val idLine = """applicationId = providers.gradleProperty("appId").get()"""
    private val selector = """androidComponents.selector().withBuildType("prototype")"""
    private val blockStart = """create("prototype") {"""
    private val fallbacks = """matchingFallbacks += "release""""

    private fun script() = File(androidRoot, "app/build.gradle.kts").readText()

    private fun properties() = File(androidRoot, "gradle.properties").readText()

    private fun prototypeBlock(script: String): String =
        Regex("""create\("prototype"\) \{\n(.*?)\n {8}\}""", RegexOption.DOT_MATCHES_ALL)
            .find(script)
            ?.groupValues
            ?.get(1)
            .orEmpty()

    private fun idProblems(
        script: String,
        properties: String,
    ): List<String> {
        val ids = properties.lines().filter { it.startsWith("appId=") }
        val assignments = Regex("""\bapplicationId\s*=""").findAll(script).count()
        return listOfNotNull(
            "applicationId is not read once from the appId property".takeIf { script.split(idLine).size != 2 },
            "more than one applicationId assignment".takeIf { assignments > 1 },
            "an applicationIdSuffix".takeIf { "applicationIdSuffix" in script },
            "the prototype block sets its own id".takeIf { "applicationId" in prototypeBlock(script) },
            "gradle.properties has ${ids.size} appId lines".takeIf { ids.size != 1 },
            "the default id is the spike id".takeIf { ids.singleOrNull()?.substringAfter('=') == spikeId },
        )
    }

    @Test
    fun `U1 the prototype id is the one appId property and not the spike id`() {
        assertEquals(emptyList<String>(), idProblems(script(), properties()))
        val gradleScripts = sourceFiles().filter { it.name.endsWith(".gradle.kts") }
        val suffixed = gradleScripts.filter { "applicationIdSuffix" in it.readText() }
        assertEquals(emptyList<File>(), suffixed.toList())
        val inBlock = "$blockStart\n            applicationId"
        val plants =
            listOf(
                script().plant(idLine, """applicationId = "org.example.fixed"""") to properties(),
                script().plant(idLine, "$idLine\n        applicationId = \"x.y\"") to properties(),
                script().plant(blockStart, "$inBlock = \"x.y\"") to properties(),
                script().plant(blockStart, "${inBlock}Suffix = \".p\"") to properties(),
                script() to properties() + "appId=a.b\n",
                script() to "appId=$spikeId\n",
            )
        plants.forEachIndexed { i, (s, p) -> assertTrue(idProblems(s, p).isNotEmpty(), "planted negative $i passed") }
    }

    private fun signingProblems(script: String): List<String> {
        val block = prototypeBlock(script)
        val required =
            listOf("""initWith(getByName("debug"))""", "isDebuggable = false", "signingConfig = null", fallbacks)
        val signing = Regex("""\bsigningConfigs\b|\bsigningConfig\s*+=\s*+(?!null\b)""")
        return required.filter { it !in block }.map { "the prototype block lacks $it" } +
            listOfNotNull(
                "isDebuggable = true".takeIf { Regex("""isDebuggable\s*=\s*true""").containsMatchIn(block) },
                // T1.59: the one exception is the pinned release section (ReleaseSigningTest), exactly as pinned
                "a signing config".takeIf { signing.containsMatchIn(script.replace(releaseSigningSection, "")) },
            )
    }

    @Test
    fun `U3 the prototype build type is initialised from debug, not debuggable and has no signing config`() {
        assertEquals(emptyList<String>(), signingProblems(script()))
        val none = "signingConfig = null"
        val plants =
            listOf(
                script().plant(none, "signingConfig = signingConfigs.getByName(\"debug\")"),
                script().plant(none, "$none\n            signingConfig = signingConfigs.debug"),
                script().plant("isDebuggable = false", "isDebuggable = true"),
                script().plant("isDebuggable = false", "isDebuggable = false\n            isDebuggable = true"),
                script().plant("$none\n", ""),
                script().plant("""initWith(getByName("debug"))""", """initWith(getByName("release"))"""),
                script().plant(fallbacks, ""),
                // T1.59: a debug-key fallback for release beside the section, or inside it
                script() + "android.buildTypes.getByName(\"release\").signingConfig = android.signingConfigs.debug\n",
                script().plant("signingConfigs.create(\"release\")", "signingConfigs.getByName(\"debug\")"),
            )
        plants.forEachIndexed { i, s -> assertTrue(signingProblems(s).isNotEmpty(), "planted negative $i passed") }
    }

    // The words are joined so that this file does not match its own scan.
    private val secretWords =
        listOf("store" + "Password", "key" + "Password", "store" + "File", "keystore" + ".properties")
    private val textExtensions = setOf("kts", "kt", "properties", "xml", "md", "toml", "txt", "yml", "yaml", "json")
    private val keyFileExtensions = setOf("jks", "keystore", "p12", "pfx")

    // T1.59: the pinned release section names the signing settings (never a value); nothing else may
    private fun secretFindings(files: List<File>): List<String> =
        files.flatMap { file ->
            val text = if (file.extension in textExtensions) file.readText().replace(releaseSigningSection, "") else ""
            val words = secretWords.filter { it in text }
            val keyFile = file.extension in keyFileExtensions || file.name == secretWords.last()
            words.map { "${file.name}: $it" } + listOfNotNull("${file.name}: a key file".takeIf { keyFile })
        }

    private fun planted(
        dir: File,
        name: String,
        text: String,
    ) = File(dir, name).apply { writeText(text) }

    @Test
    fun `U3 the android tree holds no keystore path, password or key file`() {
        val files = sourceFiles().toList()
        assertTrue(files.any { it.name == "build.gradle.kts" }, "scan found no build scripts: ${files.size}")
        assertEquals(emptyList<String>(), secretFindings(files))
        val dir = Files.createTempDirectory("proto-secret").toFile()
        try {
            secretWords.forEach { word ->
                assertEquals(listOf("x.kts: $word"), secretFindings(listOf(planted(dir, "x.kts", "val a = \"$word\""))))
            }
            listOf("debug.jks", "a.keystore", secretWords.last()).forEach { name ->
                assertEquals(listOf("$name: a key file"), secretFindings(listOf(planted(dir, name, ""))))
            }
            // T1.59: the section passes as pinned; with a literal password in it, it is a finding again
            assertEquals(emptyList<String>(), secretFindings(listOf(planted(dir, "y.kts", releaseSigningSection))))
            val literal = releaseSigningSection.plant("Password = store\n", "Password = \"x\"\n")
            val found = secretFindings(listOf(planted(dir, "y.kts", literal)))
            assertTrue("y.kts: ${secretWords.first()}" in found, "a literal password in the section passed: $found")
        } finally {
            dir.deleteRecursively()
        }
    }

    private fun versionProblems(script: String): List<String> {
        val outputs = script.indexOf("versionCode.set(")
        val codes = Regex("""\bversionCode\s*=""").findAll(script).count()
        val defaults = Regex("""\bversionCode = 1\n""").findAll(script).count()
        return listOfNotNull(
            "defaultConfig has no versionCode = 1".takeIf { defaults != 1 },
            """defaultConfig has no versionName = "0.1"""".takeIf { """versionName = "0.1"""" !in script },
            "more than one versionCode assignment".takeIf { codes > 1 },
            "versionCode is set more than once".takeIf { script.split("versionCode.set(").size != 2 },
            "the version is not set for the prototype variant only".takeIf {
                outputs < 0 || selector !in script || outputs < script.indexOf(selector)
            },
            "the identity check or an APK read-back is not wired to its own prototype task".takeIf {
                wiring.any { it !in script }
            },
            "the identity check hangs on configuration or preBuild".takeIf { "preBuild" in script },
        )
    }

    // SEC SF1 / SF3 of T1.246a: the whole statements, so that dropping one call keeps no stray literal green.
    private val packaging =
        """setOf("packagePrototype", "packagePrototypeBundle", "packagePrototypeUniversalApk", "signPrototypeBundle")"""
    private val guardFirst = "dependsOn(identity)\n        doFirst { stop.orNull?.let { throw GradleException(it) } }"

    // T1.246 open item 3: one read-back task per APK-writing task, each reading the APK its own task wrote
    private val apkChecks =
        """mapOf("packagePrototype" to "checkPrototypeApk", """ +
            """"packagePrototypeUniversalApk" to "checkPrototypeUniversalApk")"""
    private val apkInput = """"checkPrototypeApk" to variant.artifacts.get(SingleArtifact.APK),"""
    private val universalInput =
        """"checkPrototypeUniversalApk" to variant.artifacts.get(SingleArtifact.APK_FROM_BUNDLE),"""
    private val apkHang =
        """tasks.matching { it.name == "assemblePrototype" }.configureEach { """ +
            """dependsOn(checks.getValue("checkPrototypeApk")) }"""
    private val apkFinal =
        "tasks.matching { it.name in prototypeApkChecks }.configureEach {\n" +
            "        finalizedBy(checks.getValue(prototypeApkChecks.getValue(name)))\n    }"
    private val packagingEach = "tasks.matching { it.name in prototypePackaging }.configureEach {\n        $guardFirst"

    // Each check task is registered under its own map key and reads the APK of that same entry
    private val apkConsumed =
        "apkOutputs.mapValues { (name, apk) ->\n" +
            "            tasks.register<PrototypeApkCheck>(name) {\n" +
            "                apkFiles.from(apk)\n"
    private val wiring =
        listOf(packaging, packagingEach, apkChecks, apkInput, universalInput, apkConsumed, apkHang, apkFinal)

    @Test
    fun `U2 the version is set for the prototype variant only and the check is wired to its packaging only`() {
        assertEquals(emptyList<String>(), versionProblems(script()))
        val plants =
            listOf(
                script().plant("versionCode = 1\n", "versionCode = 7\n"),
                script().plant("versionCode = 1\n", "versionCode = 1\n        versionCode = 2\n"),
                script().plant("versionName = \"0.1\"", "versionName = \"0.2\""),
                script().plant(selector, """androidComponents.selector().all()"""),
                script().plant(
                    "setOf(\"packagePrototype\", \"packagePrototypeBundle\"",
                    "setOf(\"preBuild\", \"packagePrototypeBundle\"",
                ),
                script() + "tasks.named(\"preBuild\") { dependsOn(\"checkPrototypeIdentity\") }\n",
                script().plant("\n        doFirst { stop.orNull", "\n        doLast { stop.orNull"),
                script().plant("dependsOn(identity)\n", ""),
                script().plant("\"packagePrototypeBundle\", ", ""),
                script().plant(apkHang, ""),
                script().plant(apkFinal, ""),
                script().plant(", \"signPrototypeBundle\")", ")"),
                // T1.246 item 3: the universal APK's read-back dropped, or reading the normal APK, or one fixed check
                script().plant(", \"packagePrototypeUniversalApk\" to \"checkPrototypeUniversalApk\")", ")"),
                script().plant(universalInput, universalInput.replace("APK_FROM_BUNDLE", "APK")),
                script().plant("finalizedBy(checks.getValue(prototypeApkChecks.getValue(name)))", "finalizedBy(x)"),
                // both checks reading the normal APK, or one check task under a fixed name
                script().plant("apkFiles.from(apk)", "apkFiles.from(variant.artifacts.get(SingleArtifact.APK))"),
                script().plant(
                    "register<PrototypeApkCheck>(name)",
                    "register<PrototypeApkCheck>(\"checkPrototypeApk\")",
                ),
            )
        plants.forEachIndexed { i, s -> assertTrue(versionProblems(s).isNotEmpty(), "planted negative $i passed") }
    }
}
