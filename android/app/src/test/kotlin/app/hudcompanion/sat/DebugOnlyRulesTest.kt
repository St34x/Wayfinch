// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.sat

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.w3c.dom.Document
import java.io.File
import java.nio.file.Files

/**
 * T1.246 acceptance 7 and the debug-only part of 2: the `src/debug/` manifest adds an unexported About activity and one
 * unexported FileProvider with read grants and one path; the release build has none of it; no file under `src/debug/`
 * or `src/prototype/` names `DeviceKeys` or its alias-changing calls (task text "Identity facts"). Each rule runs on a
 * planted negative.
 */
class DebugOnlyRulesTest {
    private val debugManifest = File(androidRoot, "app/src/debug/AndroidManifest.xml").readText()
    private val paths = File(androidRoot, "app/src/debug/res/xml/log_export_paths.xml").readText()
    private val exportedFalse = "android:exported=\"false\""

    private fun components(doc: Document) =
        listOf("activity", "provider", "service", "receiver").flatMap { doc.all(it) }

    private fun manifestProblems(text: String): List<String> {
        val doc = parseXml(text)
        val providers = doc.all("provider")
        return buildList {
            val exported = components(doc).filter { it.android("exported") != "false" }
            exported.forEach { add("${it.android("name")} exported") }
            if (providers.size != 1) add("expected one provider, found ${providers.size}")
            providers.singleOrNull()?.let {
                if (it.android("name") != "androidx.core.content.FileProvider") add("provider is not the FileProvider")
                if (it.android("grantUriPermissions") != "true") add("grantUriPermissions is not true")
            }
        }
    }

    private fun pathProblems(text: String): List<String> {
        val entries = parseXml(text).documentElement.children()
        return buildList {
            if (entries.size != 1) add("expected one path, found ${entries.size}")
            entries.singleOrNull()?.let {
                if (it.tagName != "cache-path" || it.getAttribute("path") != "logs/") add("not cache-path logs/")
            }
        }
    }

    @Test
    fun `the debug manifest has only unexported components and one FileProvider with read grants`() {
        assertEquals(emptyList<String>(), manifestProblems(debugManifest))
    }

    @Test
    fun `a planted exported provider fails the manifest rule`() {
        val old = "$exportedFalse\n            android:grantUriPermissions"
        val planted = debugManifest.plant(old, old.replace("false", "true"))
        assertTrue(manifestProblems(planted).isNotEmpty(), "exported provider passed")
    }

    @Test
    fun `a planted provider without the grant fails the manifest rule`() {
        val planted = debugManifest.plant("grantUriPermissions=\"true\"", "grantUriPermissions=\"false\"")
        assertTrue(manifestProblems(planted).isNotEmpty(), "provider without grant passed")
    }

    @Test
    fun `a planted second provider fails the manifest rule`() {
        val extra = "<provider android:name=\"x.Y\" $exportedFalse /></application>"
        val planted = debugManifest.plant("</application>", extra)
        assertTrue(manifestProblems(planted).isNotEmpty(), "second provider passed")
    }

    @Test
    fun `a planted activity without exported false fails the manifest rule`() {
        val old = "android:name=\".debug.AboutActivity\"\n            $exportedFalse"
        val planted = debugManifest.plant(old, "android:name=\".debug.AboutActivity\"")
        assertTrue(manifestProblems(planted).isNotEmpty(), "activity without exported passed")
    }

    @Test
    fun `the FileProvider shares one path, the log export dir of the cache`() {
        assertEquals(emptyList<String>(), pathProblems(paths))
        val two = paths.plant("</paths>", "<files-path name=\"f\" path=\"x/\" /></paths>")
        assertTrue(pathProblems(two).isNotEmpty(), "two paths passed")
        val root = paths.plant("path=\"logs/\"", "path=\".\"")
        assertTrue(pathProblems(root).isNotEmpty(), "the cache root passed")
    }

    // the release APK has one provider, the received files subclass (SAT-ATT-19); the androidx class itself, the log
    // export's, stays debug only
    private fun debugLeaks(merged: String): List<String> =
        listOf("AboutActivity", "StartActivity", "logexport", "\"androidx.core.content.FileProvider\"")
            .filter { it in merged }

    @Test
    fun `the release manifest and the main sources hold nothing of the debug screens`() {
        val merged = mergedManifest()
        assertEquals(emptyList<String>(), debugLeaks(merged), "debug component in the release manifest")
        val androidx = "<provider android:name=\"androidx.core.content.FileProvider\" /></application>"
        val planted = merged.plant("</application>", androidx)
        assertTrue(debugLeaks(planted).isNotEmpty(), "the androidx FileProvider in the release manifest passed")
        val main = File(androidRoot, "app/src/main").walkTopDown().filter { it.isFile }
        assertFalse(main.any { "app.hudcompanion.debug" in it.readText() }, "src/main refers to src/debug")
    }

    private val emptyStart = "<string name=\"shell_start_screen\" translatable=\"false\" />"

    private val routerStart =
        "<string name=\"shell_start_screen\" translatable=\"false\">app.hudcompanion.ui.RouterActivity</string>"

    private fun resFiles(set: String): List<File> =
        File(androidRoot, "app/src/$set").walkTopDown().filter { it.isFile && it.extension == "xml" }.toList()

    private fun readMain(): String = File(androidRoot, "app/src/main/res/values/strings_router.xml").readText()

    /** T1.382a: the router is the launcher's start screen in every build, named once, in the main source set. */
    private fun startProblems(
        shell: String,
        main: String,
    ): List<String> =
        buildList {
            if (emptyStart !in shell) add("the shell library's start screen is not empty")
            if (routerStart !in main) add("src/main names no router as the start screen")
            for (set in listOf("debug", "release", "prototype")) {
                resFiles(set).filter { "shell_start_screen" in it.readText() }.forEach { add("${it.path} names it") }
            }
        }

    @Test
    fun `T1_382a the launcher start screen is the router in every build and only src main names it`() {
        val shell = File(androidRoot, "shell/src/main/res/values/strings_shell.xml").readText()
        assertEquals(emptyList<String>(), startProblems(shell, readMain()))
        val planted = shell.plant(emptyStart, "<string name=\"shell_start_screen\">x.Y</string>")
        assertTrue(startProblems(planted, readMain()).isNotEmpty(), "a start screen in the shell library passed")
    }

    @Test
    fun `T1_382a a build with an empty start screen is caught - release opened nothing`() {
        val shell = File(androidRoot, "shell/src/main/res/values/strings_shell.xml").readText()
        val emptied = readMain().plant(routerStart, emptyStart)
        assertTrue(startProblems(shell, emptied).isNotEmpty(), "an empty start screen in src/main passed")
    }

    // activeAlias() retires stale aliases and newEnrolmentKey() creates a key: a debug screen must not change identity
    private val identityNames = Regex("""\b(DeviceKeys|activeAlias|newEnrolmentKey)\b""")

    private fun identityUses(files: Map<String, String>): List<String> =
        files.flatMap { (path, text) -> identityNames.findAll(text).map { "$path: ${it.value}" }.toList() }

    // the prototype build type compiles src/debug and its own default source set src/prototype into the signed APK;
    // a source set that does not exist is an empty walk
    private fun debugSources(app: File = File(androidRoot, "app")): Map<String, String> =
        buildMap {
            for (set in listOf("debug", "prototype")) {
                val root = File(app, "src/$set")
                val files = root.walkTopDown().filter { it.isFile }
                files.forEach { put("$set/${it.relativeTo(root).invariantSeparatorsPath}", it.readText()) }
            }
        }

    @Test
    fun `no file under src debug or src prototype names the device identity keys`() {
        val sources = debugSources()
        val about = sources.keys.any { it.startsWith("debug/") && it.endsWith("AboutActivity.kt") }
        assertTrue(about, "the walk did not reach the About screen")
        assertEquals(emptyList<String>(), identityUses(sources))
    }

    @Test
    fun `a planted file under src prototype that names DeviceKeys fails the identity rule`() {
        val app = Files.createTempDirectory("debug-only").toFile()
        try {
            val plant = File(app, "src/prototype/kotlin/app/hudcompanion/debug/Plant.kt")
            plant.parentFile.mkdirs()
            plant.writeText("val keys = DeviceKeys::class\n")
            val path = "prototype/kotlin/app/hudcompanion/debug/Plant.kt"
            assertEquals(listOf("$path: DeviceKeys"), identityUses(debugSources(app)))
        } finally {
            app.deleteRecursively()
        }
    }

    @Test
    fun `a planted About screen that reads the active alias fails the identity rule`() {
        val about = debugSources().entries.single { it.key.endsWith("AboutActivity.kt") }
        val reads = "val facts = installedFacts(this)\n        DeviceKeys(KeyLevelPolicy.HARDWARE) {}.activeAlias()"
        val planted = about.value.plant("val facts = installedFacts(this)", reads)
        assertEquals(2, identityUses(mapOf(about.key to planted)).size)
        val keys = "import app.hudcompanion.hermeslink.identity.DeviceKeys as Keys\nimport java.io.File"
        val aliased = about.value.plant("import java.io.File\n", "$keys\n")
        assertEquals(1, identityUses(mapOf(about.key to aliased)).size, "an import alias of DeviceKeys passed")
    }
}
