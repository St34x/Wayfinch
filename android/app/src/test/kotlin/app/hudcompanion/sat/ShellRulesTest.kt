// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.sat

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

/**
 * T1.382b, the shell's source rules and the SEC T1.382a findings it carries: S-2 the router's test seam is not in the
 * release build; S-3 the start-screen hook passes the STRICT intent tripwire (`readsIntent` of SourceRulesTest), not
 * only the M45 one; the shell, its navigation and its pages never start, stop or bind a service (screens observe; the
 * service owns the link); the bar's names are the four tab keys in bar order; no user-visible string says Modules.
 * Every rule runs on a planted negative.
 */
class ShellRulesTest {
    private fun read(path: String) = File(androidRoot, path).readText()

    private val ui = "app/src/main/kotlin/app/hudcompanion/ui"
    private val seam = "app/src/%s/kotlin/app/hudcompanion/ui/RouterTestHome.kt"

    /** The S-2 problems of [release] (the release seam) and [main] (every main source text). */
    private fun seamProblems(
        release: String,
        main: List<String>,
    ): List<String> =
        buildList {
            if (Regex("""\bvar\b""").containsMatchIn(release)) add("the release seam can be set")
            if (main.any { "testHome" in it }) add("src/main names testHome")
            if (main.any { Regex("""RouterTestHome\.name\s*=[^=]""").containsMatchIn(it) }) add("src/main sets it")
        }

    private fun mainTexts(): List<String> =
        File(androidRoot, "app/src/main/kotlin")
            .walkTopDown()
            .filter { it.isFile }
            .map { it.readText() }
            .toList()

    @Test
    fun `S-2 the router test seam is a constant null in release and src main never sets it`() {
        val release = read(seam.format("release"))
        assertTrue("val name: String? = null" in release, "the release seam is not a constant null")
        assertTrue("var name" in read(seam.format("debug")), "the debug seam is gone")
        assertEquals(emptyList<String>(), seamProblems(release, mainTexts()))
        val settable = release.plant("val name", "var name")
        assertEquals(1, seamProblems(settable, mainTexts()).size, "a settable release seam passed")
        assertEquals(1, seamProblems(release, listOf("RouterTestHome.name = \"x.Y\"")).size, "a main write passed")
    }

    // the strict tripwire of SourceRulesTest (`readsIntent`) widened by SEC T1.382b S-3-a: `intent` and `extra` match
    // INSIDE a name too (`taskInfo.baseIntent`, `getStringExtra`), over the code with comments and the three uses of
    // the Intent class that the hook needs removed
    private val readsIntent = Regex("""(?i)intent|extra|\b(data|getData|dataString|clipData)\b""")
    private val allowed = listOf("import android.content.Intent\n", "Intent()", "Intent.FLAG_ACTIVITY_NEW_TASK")
    private val comment = Regex("""(^|\s)//.*$""")

    private fun code(text: String): String {
        val lines = text.lines().filterNot { it.trimStart().let { l -> l.startsWith("*") || l.startsWith("/**") } }
        val bare = lines.joinToString("\n") { comment.replace(it, "") } + "\n"
        return allowed.fold(bare) { acc, use -> acc.replace(use, "") }
    }

    @Test
    fun `S-3 the start screen hook passes the strict intent tripwire and its seven misses are caught`() {
        val hook = read("shell/src/main/kotlin/app/hudcompanion/shell/StartScreen.kt")
        assertTrue(allowed.all { it in hook }, "the hook changed: re-check the allowed uses")
        assertEquals(null, readsIntent.find(code(hook))?.value)
        val misses =
            listOf(
                "with(intent) { startActivity(this) }",
                "run(intent::getData)",
                "Router.go(this, intent)",
                "override fun onNewIntent(i: Intent) { i.toString() }",
                // SEC T1.382b S-3-a: the base intent of an own task is the caller's intent, extras included
                "appTasks.first().taskInfo.baseIntent.getStringExtra(\"k\")",
                "appTasks.first().taskInfo.baseIntent.component",
                "val u = \"a//b\"; val d = intent.data",
            )
        misses.forEach { assertNotNull(readsIntent.find(code("$hook\n$it\n")), "planted negative passed: $it") }
    }

    private val serviceUse = Regex("""\b(startService|stopService|startForegroundService|bindService|LinkService)\b""")

    private val shellNames = setOf("ShellActivity.kt", "PageStack.kt")

    private fun shellFiles(): Map<String, String> =
        File(androidRoot, ui)
            .walkTopDown()
            .filter { it.isFile && (it.parentFile.name == "pages" || it.name in shellNames) }
            .associate { it.name to it.readText() }

    @Test
    fun `the shell and its pages never start stop or bind a service`() {
        val files = shellFiles()
        // T1.383a: + HomeWords.kt; T1.386a: + GlassesPageModel.kt, GlassesPageViews.kt
        // T1.384b: + AssistantModel.kt; T1.384c1: + AssistantGlyph.kt, AssistantViews.kt
        // T1.383b: + BannerHooks.kt, HomeBanners.kt; T1.264b: + TodoPage.kt; T1.450: + BatteryAsk.kt
        // T1.462: + PositionPage.kt; NF-5: + NotificationsModel.kt, NotificationsPage.kt, DisplayTimeSheet.kt
        // I-15: + VoicePage.kt, VoiceModel.kt, FillerWordsPage.kt; I-15b: StepperRow.kt gone, + VoiceValueRows.kt
        // the chat with the agent chip: + AssistantChatModel.kt, AssistantComposer.kt; I-15b v4: VoiceLanguageNames.kt,
        // VoiceFillerWordsPage.kt, VoiceAddLanguage.kt
        // SET-1: + BackgroundPage.kt, DisplayPage.kt, NumberChoice.kt, SettingsRows.kt, WeatherUnitsPage.kt
        // POS-TILT: + HeadUpPage.kt (the HeadUp display page, opened from the Display page)
        // AGENT-PICKER: + AgentPickerSheet.kt
        // RC-3b: + RepliesRow.kt, RepliesSheet.kt
        // MD-2: + ChatMarkdown.kt
        // ATT-5: + AssistantFiles.kt, AssistantFileChips.kt (the composer's attach glyph and pending file chips)
        // COMPOSER-EXPAND: + AssistantEditor.kt, ComposerLimits.kt (the full-screen message editor and its two limits)
        // FILES-FROM-AGENT-2: + AssistantAgentFiles.kt (the agent's file card row and its three-dots menu)
        // FILES-FROM-AGENT-3: + AssistantSave.kt, AssistantFileMenu.kt (the Save flow and the file card menu moved out)
        // FILES-FROM-AGENT-4: + AssistantPreview.kt, AssistantPreviewContent.kt, AssistantPreviewRules.kt,
        // AssistantPdfPages.kt, AssistantPdfColumn.kt (the in-app full-screen preview of a file)
        assertEquals(54, files.size, "the shell files moved: ${files.keys}")
        assertEquals(emptyMap<String, String>(), files.filterValues { serviceUse.containsMatchIn(it) })
        val planted = files.getValue("ShellActivity.kt").plant("        nav.back()\n", "        stopService(x)\n")
        assertTrue(serviceUse.containsMatchIn(planted), "planted negative passed")
    }

    private val tabKeys = listOf("app_tab_home", "app_tab_assistant", "app_tab_plugins", "app_tab_settings")

    private fun tabOrder(shell: String): List<String> =
        Regex("""R\.string\.(app_tab_\w+)""").findAll(shell).map { it.groupValues[1] }.toList()

    @Test
    fun `the bar names are the four tab keys in bar order and every key has an English value`() {
        val shell = read("$ui/ShellActivity.kt")
        assertEquals(tabKeys, tabOrder(shell))
        val strings = read("app/src/main/res/values/strings_shell_tabs.xml")
        val values = listOf("Home", "Assistant", "Plugins", "Settings")
        tabKeys.zip(values).forEach { (key, value) -> assertTrue("name=\"$key\">$value<" in strings, key) }
        val swapped = shell.plant("R.string.app_tab_home)", "R.string.app_tab_plugins)")
        assertTrue(tabOrder(swapped) != tabKeys, "planted negative passed")
    }

    private fun modules(texts: List<String>): List<String> =
        texts.flatMap { xml -> Regex(""">([^<]*\bModules?\b[^<]*)<""").findAll(xml).map { it.groupValues[1] }.toList() }

    @Test
    fun `no user-visible string of the app says Modules - the tab is Plugins`() {
        val res =
            listOf("main", "debug").flatMap { set ->
                val files = File(androidRoot, "app/src/$set/res").walkTopDown().filter { it.extension == "xml" }
                files.map { it.readText() }
            }
        assertTrue(res.any { "app_tab_plugins" in it }, "the scan did not reach the tab strings")
        assertEquals(emptyList<String>(), modules(res))
        assertEquals(1, modules(listOf("<string name=\"app_tab_plugins\">Modules</string>")).size, "planted passed")
    }
}
