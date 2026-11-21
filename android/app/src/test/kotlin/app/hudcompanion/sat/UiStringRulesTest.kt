// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.sat

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

/**
 * T1.74: no shipped Kotlin source holds a UI string literal (rules and their known gaps: [UiStringRules]). The i18n
 * files themselves (lint.xml, resources.properties, the locale config switch) are pinned here too.
 */
class UiStringRulesTest {
    private val plants =
        listOf(
            "Text(\"Hello\")",
            "Text( \"Hello\", modifier = m)",
            "Text(\n    \"Hello\",\n)",
            "Text(modifier = m, text = \"Hello\")",
            "TextField(label = { Text(\"Name\") })",
            "OutlinedTextField(label = \"Name\")",
            "Icon(icon, contentDescription = \"Back\")",
            "TopAppBar(title = \"Settings\")",
            "Text(\"\"\"Hello\"\"\")",
            "Text(\"\$name\")",
            // a string that holds comment markers must not hide what follows it
            "intent.type = \"image/*\"\nText(\"Hello\")\n/** doc */",
            "val sep = \"a//b\"; Text(\"Hello\")",
            "// a comment\nval s = \"//\"; Text(\"Hello\")",
            "BasicText(\"Hello\")",
            "Icon(Icons.Default.Add, \"Add\")",
            "Modifier.clickable(onClickLabel = \"Open settings\")",
            "showSnackbar(message = \"Saved\", actionLabel = \"Undo\")",
            "Modifier.semantics { stateDescription = \"On\" }",
            "TextField(value = v, onValueChange = c, placeholder = \"Type\")",
            "Text(AnnotatedString(\"Hello\"))",
            "Text(buildString { append(a) })",
        )

    private val allowed =
        listOf(
            "Text(stringResource(R.string.hello))",
            "Text(text = title)",
            "Icon(icon, contentDescription = null)",
            "val title = \"Settings\"",
            "if (text == \"x\") return",
            "// Text(\"Hello\")",
            "/* Text(\"Hello\") */",
            "/**\n * Text(\"Hello\") in a comment\n */\nval a = 1",
            "val url = \"https://example.com\"",
            "val glob = \"**/*.kt\"\n/** doc */",
            "rememberInfiniteTransition(label = \"pulse\")",
            "val alpha by animateFloatAsState(target, animationSpec = tween(300), label = \"alpha\")",
            "transition.animateColor(label = \"tint\") { it }",
            "error(\"title = \" + title)",
            "/* outer /* inner */ Text(\"x\") */",
            "val doc = \"\"\"Text(\"x\")\"\"\"",
        )

    @Test
    fun `no shipped Kotlin source holds a UI string literal`() {
        val sources = sourceFiles().filter { it.extension == "kt" && UiStringRules.isShipped(it) }.toList()
        assertTrue(sources.any { it.name == "MainActivity.kt" }, "scan found no sources: ${sources.size}")
        assertTrue(sources.none { "g2driver" in it.path }, "the vendored driver must be exempt")
        val found = sources.flatMap { file -> UiStringRules.literals(file.readText()).map { "${file.name}: $it" } }
        assertEquals(emptyList<String>(), found)
    }

    @Test
    fun `the rules flag every planted literal and pass the allowed code`() {
        plants.forEach { assertTrue(UiStringRules.literals(it).isNotEmpty(), "planted negative passed: $it") }
        allowed.forEach { assertEquals(emptyList<String>(), UiStringRules.literals(it), "allowed text flagged: $it") }
    }

    @Test
    fun `a violation is reported with its line`() {
        assertEquals(listOf("line 2: Text(\"Hello\")"), UiStringRules.literals("val a = 1\nText(\"Hello\")\n"))
    }

    @Test
    fun `source sets are classified shipped or not and only exact directories are exempt`() {
        fun shipped(path: String) = UiStringRules.isShipped(File(androidRoot, path))
        assertTrue(shipped("shell/src/main/kotlin/a/B.kt"))
        assertTrue(shipped("modules/clock/src/debug/kotlin/a/B.kt"))
        assertEquals(false, shipped("app/src/test/kotlin/a/B.kt"))
        assertEquals(false, shipped("app/src/androidTest/kotlin/a/B.kt"))
        assertEquals(false, shipped("protocol/src/main/kotlin/app/hudcompanion/protocol/generated/B.kt"))
        assertEquals(false, shipped("third_party/g2-driver/src/main/kotlin/app/hudcompanion/g2driver/B.kt"))
        // a package that is merely called like an exempt directory is scanned
        assertTrue(shipped("app/src/main/kotlin/app/hudcompanion/generated/Screen.kt"))
        assertTrue(shipped("app/src/main/kotlin/third_party/Screen.kt"))
        assertTrue(shipped("third_party/g2-driver/src/main/kotlin/app/hudcompanion/ui/Screen.kt"))
        UiStringRules.exemptDirs.forEach { assertTrue(File(androidRoot, it).isDirectory, "stale exemption: $it") }
    }

    private fun androidFile(path: String) = File(androidRoot, path).readText()

    @Test
    fun `lint treats hard-coded text, setText and missing translations as errors`() {
        val severities =
            parseXml(androidFile("lint.xml"))
                .all("issue")
                .associate { it.getAttribute("id") to it.getAttribute("severity") }
        for (id in listOf("HardcodedText", "SetTextI18n", "MissingTranslation")) {
            assertEquals("error", severities[id], "lint.xml: $id")
        }
    }

    @Test
    fun `English is the unqualified locale and the app generates its locale config`() {
        val properties = androidFile("app/src/main/res/resources.properties").lines()
        assertTrue("unqualifiedResLocale=en" in properties)
        assertTrue(Regex("""generateLocaleConfig\s*=\s*true""").containsMatchIn(androidFile("app/build.gradle.kts")))
        assertTrue(parseXml(androidFile("app/src/main/res/values/strings.xml")).all("string").isNotEmpty())
    }
}
