// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.debug

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

/**
 * T1.456 (Q23): source scans of every debug screen (JVM; the working directory of a unit test is `android/app`).
 * (1) No new button: each button of a debug screen is on the allowlist below with its class; a step button (a phone
 * button that sends a message, an ENTER or an EXIT by hand) has no class here and turns the scan red.
 * (2) No size literal and every Activity applies the system bar insets (`PageFrame` or `fitSystemBars()`).
 * (3) The screen texts exist in English (`res/values`) and the Russian ones are kept under the same keys in
 * `src/debug/i18n-pending/` (a `values-ru` folder in this app fails `StringCatalogTest`: no other locale exists).
 */
class DebugScreenRulesTest {
    private val root = File("src/debug/kotlin")
    private val sources: List<File> get() = root.walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()

    /** `file | control | class` rows; class is export / probe / phone function / navigation / dialog / gallery. */
    private val allowed =
        listOf(
            "AboutActivity.kt|export log|export",
            "LinkSettingsActivity.kt|enrol this phone again|phone function",
            "LinkSettingsActivity.kt|dialog continue|dialog",
            "LinkSettingsActivity.kt|dialog cancel|dialog",
            "KitFormsActivity.kt|gallery sample button (empty action)|gallery",
            "KitFormsActivity.kt|gallery sample button pair (empty action)|gallery",
            "ReEnrolDialog.kt|dialog cancel|dialog",
            "ReEnrolDialog.kt|dialog continue|dialog",
            "PrototypeActivity.kt|send|phone function",
            "PrototypeActivity.kt|connect glasses|phone function",
            "PrototypeActivity.kt|cancel connecting|phone function",
            "PrototypeActivity.kt|forget glasses|phone function",
            "PrototypeActivity.kt|about|navigation",
            "PrototypeActivity.kt|settings|navigation",
            "TryAgainBanner.kt|try again and enrol again (one helper builds both)|phone function",
        )

    private val buttonToken =
        Regex("""(?<![A-Za-z])(Button|KitButton|KitButtonPair)\(|setPositiveButton\(|setNegativeButton\(""")

    private fun counts(rows: List<String>): Map<String, Int> = rows.groupingBy { it.substringBefore('|') }.eachCount()

    @Test
    fun `every button of a debug screen is on the allowlist and none is a step button`() {
        val found =
            sources
                .map { it.name to code(it).lines().sumOf { l -> buttonToken.findAll(l).count() } }
                .filter { it.second > 0 }
                .toMap()
        assertEquals(counts(allowed).toSortedMap(), found.toSortedMap(), "a button was added or removed")
        assertTrue(allowed.none { it.endsWith("|step") }, "a step button has no place on a test screen")
    }

    @Test
    fun `no debug source builds a message enter or exit by hand from a button`() {
        val handSend = Regex("""Wake|Enter\(|Exit\(|NativeAiFrames|ASK|ANALYSE""")
        val screens = sources.filter { it.name.endsWith("Activity.kt") && it.name != "PrototypeActivity.kt" }
        screens.forEach { f ->
            assertTrue(handSend.find(code(f)) == null, "${f.name} builds a protocol frame by hand")
        }
    }

    @Test
    fun `no debug screen sets its own pixel dp or sp literal`() {
        val literal =
            listOf(
                Regex("""setPadding\([^)]*[0-9]"""),
                Regex("""TypedValue\.applyDimension"""),
                Regex("""\b[0-9]+\.dp\b"""),
                Regex("""\b[0-9]+(dp|sp|dip)\b"""),
                Regex("""setTextSize\([^)]*[0-9]"""),
                Regex("""setMargins\([^)]*[0-9]"""),
            )
        sources.filter { it.name.endsWith("Activity.kt") || it.name.startsWith("TryAgain") }.forEach { f ->
            code(f).lines().forEachIndexed { i, line ->
                literal.forEach { r ->
                    assertTrue(!r.containsMatchIn(line), "${f.name}:${i + 1} has a size literal: $line")
                }
            }
        }
    }

    @Test
    fun `every debug activity applies the system bar insets`() {
        val activities = sources.filter { it.name.endsWith("Activity.kt") && ": Activity()" in it.readText() }
        assertTrue(activities.size >= 5, "found ${activities.map { it.name }}")
        activities.forEach { f ->
            val text = code(f)
            assertTrue("PageFrame(" in text || ".fitSystemBars()" in text, "${f.name} does not apply the insets")
        }
    }

    @Test
    fun `the diagnostic strings exist in English and Russian under the same keys`() {
        val en = keys(File("src/debug/res/values/strings_diag.xml"))
        val ru = keys(File("src/debug/i18n-pending/values-ru-strings_diag.xml"))
        assertTrue(en.isNotEmpty(), "no English diagnostic strings")
        assertEquals(en, ru, "the Russian keys differ from the English ones")
    }

    private fun keys(file: File): Set<String> =
        Regex("""<(?:string|string-array) name="([a-z0-9_]+)"""")
            .findAll(file.readText())
            .map { it.groupValues[1] }
            .toSet()

    /** The file's code with `//` line comments and KDoc dropped, so a word in a comment is not a finding. */
    private fun code(file: File): String =
        file
            .readText()
            .replace(Regex("""(?s)/\*.*?\*/"""), "")
            .lines()
            .joinToString("\n") { it.substringBefore("//") }
}
