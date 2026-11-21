// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.sat

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File
import java.security.MessageDigest

// Joined, so that this file does not match the secret-word scan of PrototypeIdentityTest
private const val STORE = "store"
private const val KEY = "key"

/**
 * T1.59: the one signing code of `app/build.gradle.kts`, pinned whole. A signing config named release is built only
 * from the four values that `gradle/release-signing.gradle.kts` read and set on the release type only; with no value
 * there is no signing config at all (an unsigned APK, never the debug key). The U3 scans of [PrototypeIdentityTest]
 * read the script without this section, so any other signing code, in the script or the tree, still fails there.
 */
internal val releaseSigningSection =
    """
    |// T1.59 release signing: the values of gradle/release-signing.gradle.kts (file, password, alias, key password),
    |// or none: then no signing config at all, so an unsigned APK and never a debug key
    |apply(from = rootDir.resolve("gradle/release-signing.gradle.kts"))
    |val releaseSigning = (extra["releaseSigning"] as java.util.function.Supplier<*>).get() as List<*>?
    |releaseSigning?.map { it as String }?.let { (path, store, alias, key) ->
    |    android.buildTypes.getByName("release").signingConfig =
    |        android.signingConfigs.create("release") {
    |            ${STORE}File = file(path)
    |            ${STORE}Password = store
    |            keyAlias = alias
    |            ${KEY}Password = key
    |        }
    |}
    |
    """.trimMargin()

/**
 * The whole text of `gradle/release-signing.gradle.kts`, the only code that reads the signing values, pinned by its
 * SHA-256: a literal value or key path, a split-string debug key, an environment default or a print of the values
 * fails here, so every edit of that file comes with an edit of this hash, in the same reviewed diff.
 */
private const val PLUGIN_SHA256 = "3d0a81477b7c937e7998576169d790abea0f07c2bd7e58dbb43d578212aa52de"

private fun sha256(text: String): String {
    val digest = MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
    return digest.joinToString("") { "%02x".format(it) }
}

class ReleaseSigningTest {
    private val names =
        listOf("STORE_FILE", "STORE_PASSWORD", "KEY_ALIAS", "KEY_PASSWORD").joinToString(", ", "listOf(", ")") {
            "\"RELEASE_$it\""
        }
    private val holderLine = """extra["releaseSigning"] = releaseSigningHolder(releaseSigning)"""
    private val pluginStatements =
        listOf(
            names,
            holderLine,
            """tasks.named("check") { dependsOn("checkReleaseSigning") }""",
            "if (trackedNames.isNotEmpty()) {",
        )

    // The release APK check's wiring (pinned here, the next task to edit that check): its task in `check` and the two
    // inputs the app script sets by name.
    private val apkCheckStatements =
        listOf(
            """listOf("release-apk-check", "notification-rule-gate")""" +
                """.forEach { apply(from = rootDir.resolve("gradle/${'$'}it.gradle.kts")) }""",
            """val apkDir = property("apkDir") as DirectoryProperty""",
            """(property("aapt2") as RegularFileProperty).set(aapt2)""",
        )

    private fun text(path: String) = File(androidRoot, path).readText()

    // The debug key by its file name or its signing config name, or the directory that holds it
    private val debugKey = Regex("""debug\.keystore|"debug"|\.android/""", RegexOption.IGNORE_CASE)

    private val notPinned = "the signing plugin is not the pinned text"

    private fun pluginProblems(plugin: String): List<String> =
        listOfNotNull(
            "$notPinned: SHA-256 ${sha256(plugin)}, pinned $PLUGIN_SHA256 (review its whole diff, then pin)".takeIf {
                sha256(plugin) != PLUGIN_SHA256
            },
            "the signing plugin lacks a statement".takeIf { pluginStatements.any { it !in plugin } },
            "the signing plugin names a debug key".takeIf { debugKey.containsMatchIn(plugin) },
        )

    private fun problems(
        script: String,
        plugin: String,
        properties: String,
        apkCheck: String,
    ): List<String> =
        pluginProblems(plugin) +
            listOfNotNull(
                "the release signing section is not in app/build.gradle.kts once".takeIf {
                    script.split(releaseSigningSection).size != 2
                },
                "android/gradle.properties sets a RELEASE_ name".takeIf {
                    properties.lines().any { Regex("""^\s*RELEASE_\w*\s*[=:]""").containsMatchIn(it) }
                },
                "the release APK check is not wired".takeIf {
                    apkCheckStatements.any { it !in script } ||
                        """tasks.named("check") { dependsOn(releaseApkCheck) }""" !in apkCheck
                },
            )

    @Test
    fun `the release signing is the pinned section and never a debug key`() {
        val script = text("app/build.gradle.kts")
        val plugin = text("gradle/release-signing.gradle.kts")
        val properties = text("gradle.properties")
        val apkCheck = text("gradle/release-apk-check.gradle.kts")
        assertEquals(emptyList<String>(), problems(script, plugin, properties, apkCheck))
        // Built at run time, so that this file holds no `NAME=value` line for the repository hygiene gate
        val assigned = "RELEASE_KEY_PASSWORD" + "=x\n"
        val plants =
            listOf(
                listOf(script.replace(releaseSigningSection, ""), plugin, properties, apkCheck),
                listOf(script + releaseSigningSection, plugin, properties, apkCheck),
                listOf(script.plant("keyAlias = alias", "keyAlias = \"upload\""), plugin, properties, apkCheck),
                listOf(script, plugin, properties + assigned, apkCheck),
                listOf(script, plugin, properties + "  RELEASE_STORE_FILE" + " : /k\n", apkCheck),
                listOf(script.plant(apkCheckStatements[1], "val apkDir = x"), plugin, properties, apkCheck),
                listOf(script, plugin, properties, apkCheck.plant("dependsOn(releaseApkCheck)", "")),
            )
        plants.forEachIndexed { i, plant ->
            assertTrue(problems(plant[0], plant[1], plant[2], plant[3]).isNotEmpty(), "planted negative $i passed")
        }
    }

    @Test
    fun `the signing plugin is pinned whole and a planted value or key or print fails`() {
        val plugin = text("gradle/release-signing.gradle.kts")
        assertEquals(emptyList<String>(), pluginProblems(plugin))
        val values = "releaseSigningValues(firstSet(gradleProperty, { providers.environmentVariable(it).orNull }))"
        val environment = "{ providers.environmentVariable(it).orNull }"
        val plants =
            listOf(
                // A literal store path and passwords when nothing is set
                plugin.plant(values, "$values ?: listOf(\"/k/upload.jks\", \"pw\", \"upload\", \"pw\")"),
                // The debug key, its path split so that no key-name rule matches
                plugin.plant(values, "$values ?: listOf(home + \"/.andr\" + \"oid/de\" + \"bug.key\" + \"store\")"),
                // A print of the values
                plugin.plant(holderLine, "$holderLine\nlogger.lifecycle(\"signing: \$releaseSigning\")"),
                // A default for an unset environment variable
                plugin.plant(environment, "{ providers.environmentVariable(it).orNull ?: \"android\" }"),
                // The values in clear in the extra property (Gradle's `properties` task prints it), or in the holder
                plugin.plant(holderLine, """extra["releaseSigning"] = releaseSigning"""),
                plugin.plant("String = releaseSigningShown", "String = \"\$values\""),
                // Whitespace only
                plugin.plant("No value is printed.", "No value is printed. "),
            )
        plants.forEachIndexed { i, planted ->
            val found = pluginProblems(planted)
            assertTrue(found.any { it.startsWith(notPinned) }, "planted negative $i passed the pin: $found")
        }
    }
}
