// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.sat

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

/**
 * T1.371 [operator 2026-11-04] "Allow screenshots": every `Activity` of the app (all modules, main, debug and release
 * sources) routes through the one helper `ScreenCapture.apply(this)`, called before `super.onCreate`, so no screen
 * misses the `FLAG_SECURE` decision; no other source sets or clears the flag itself; and every activity a manifest
 * declares has a scanned source class (an activity the scan cannot see would escape the rule). Planted negatives: a
 * screen without the call, a call after `super.onCreate`, a screen that sets the flag itself, an undeclared screen.
 */
class ScreenCaptureRuleTest {
    private val helper = "ScreenCapture.kt"
    private val apply = "ScreenCapture.apply(this)"
    private val activityClass =
        Regex("""\bclass\s+(\w+)\s*(?:\([^)]*\))?\s*:\s*(?:\w+\.)*(?:Component|AppCompat|Fragment)?Activity\(\)""")
    private val flagUse = Regex("""\bFLAG_SECURE\b""")

    private fun isProductSource(file: File): Boolean {
        val path = file.invariantSeparatorsPath
        val test = listOf("/src/test/", "/src/androidTest/", "/src/debug/test/", "/fixtures/").any { it in path }
        return file.extension == "kt" && "/src/" in path && !test
    }

    private val sources: Map<String, String> by lazy {
        sourceFiles().filter(::isProductSource).associate { it.invariantSeparatorsPath to it.readText() }
    }

    private val manifests: List<String> by lazy {
        sourceFiles()
            .filter { it.name == "AndroidManifest.xml" && "/src/androidTest/" !in it.invariantSeparatorsPath }
            .map { it.readText() }
            .toList()
    }

    /** Every rule break of [files]: an activity without the call first, a flag set outside the helper. */
    private fun violations(files: Map<String, String>): List<String> {
        val broken = mutableListOf<String>()
        files.forEach { (path, text) ->
            activityClass.findAll(text).forEach { match ->
                val call = text.indexOf(apply)
                val created = text.indexOf("super.onCreate(")
                if (call < 0 || created < 0 || call > created) broken += "${match.groupValues[1]}: no $apply first"
            }
            val code = text.lines().filterNot { it.trimStart().startsWith("*") }.map { it.substringBefore("//") }
            if (!path.endsWith("/$helper") && code.any { flagUse.containsMatchIn(it) }) broken += "$path: FLAG_SECURE"
        }
        return broken
    }

    private fun activities(files: Map<String, String>): Set<String> =
        files.values.flatMap { text -> activityClass.findAll(text).map { it.groupValues[1] }.toList() }.toSet()

    private fun declared(texts: List<String>): Set<String> =
        texts
            .flatMap { xml -> parseXml(xml).all("activity").mapNotNull { it.android("name") } }
            .map { it.substringAfterLast('.') }
            .toSet()

    @Test
    fun `every activity calls the one helper before super onCreate and nothing else sets the flag`() {
        val found = activities(sources)
        assertTrue(found.size >= MIN_ACTIVITIES, "scan found too few activities: $found")
        assertTrue("ShellActivity" in found, "T1.382b: the scan does not cover the shell")
        assertTrue(sources.keys.any { it.endsWith("/shell/$helper") }, "the helper was not scanned")
        assertEquals(emptyList<String>(), violations(sources))
    }

    @Test
    fun `every activity a manifest declares is a scanned source class`() {
        val names = declared(manifests)
        assertTrue(names.size >= MIN_ACTIVITIES, "manifests list too few activities: $names")
        assertEquals(emptySet<String>(), names - activities(sources))
    }

    @Test
    fun `planted negatives - a screen bypassing the helper fails the rule`() {
        val (path, text) = sources.entries.single { it.key.endsWith("/AboutActivity.kt") }
        val line = text.lines().single { apply in it } + "\n"
        val without = text.plant(line, "")
        assertEquals(1, violations(mapOf(path to without)).size, "a screen without the call passed")
        val late = without.plant("super.onCreate(savedInstanceState)\n", "super.onCreate(savedInstanceState)\n$line")
        assertEquals(1, violations(mapOf(path to late)).size, "a call after super.onCreate passed")
        val setFlag = "        window.setFlags(LayoutParams.FLAG_SECURE, LayoutParams.FLAG_SECURE)\n"
        val own = text.plant(line, line + setFlag)
        assertEquals(1, violations(mapOf(path to own)).size, "a screen setting the flag itself passed")
        val extra = """<manifest><application><activity android:name=".Hidden" /></application></manifest>"""
        val withNs = extra.replace("<manifest>", """<manifest xmlns:android="$ANDROID_NS">""")
        assertEquals(setOf("Hidden"), declared(listOf(withNs)) - activities(sources), "an undeclared screen passed")
    }

    private companion object {
        const val MIN_ACTIVITIES = 6
    }
}
