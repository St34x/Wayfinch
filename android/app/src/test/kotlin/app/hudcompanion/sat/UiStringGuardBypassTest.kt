// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.sat

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File
import java.nio.file.Files

/**
 * QA of T1.74: what the Compose literal tripwire ([UiStringRules]) catches, what it passes on purpose, and what it
 * cannot see. Tests named `KNOWN GAP` pin a hole the tripwire does not claim to close (it is "a tripwire, not a
 * parser", its KDoc lists them); when one is closed, the test fails and is rewritten to expect the hit.
 */
class UiStringGuardBypassTest {
    private fun hits(source: String): List<String> = UiStringRules.literals(source)

    private fun assertAllHit(sources: List<String>) =
        sources.forEach { assertTrue(hits(it).isNotEmpty(), "the guard missed: $it") }

    private fun assertNoneHit(sources: List<String>) =
        sources.forEach { assertEquals(emptyList<String>(), hits(it), "the guard flagged: $it") }

    @Test
    fun `a literal is caught however the call is laid out`() {
        assertAllHit(
            listOf(
                "Text(\n    // why\n    \"Hello\",\n)",
                "Text(\r\n    \"Hello\"\r\n)",
                "Text(modifier = m,\n    text =\n        \"Hello\",\n)",
                "Text(modifier = m,\n    text\n    = \"Hello\")",
                "Text(text=\"Hello\")",
                "Text (\"Hello\")",
                "Text(/* why */ \"Hello\")",
                "androidx.compose.material3.Text(\"Hello\")",
                "val a = 1; Text(\"Hello\")",
                "Text((\"Hello\"))",
                "Text(text = (\"Hello\"))",
            ),
        )
    }

    @Test
    fun `a literal is caught as a template, raw string, concatenation or semantics property`() {
        assertAllHit(
            listOf(
                "Text(\"\$a b\")",
                "Text(\"\${a.b} items\")",
                "Text(\"\"\"raw\"\"\")",
                "Text(\"Hello \" + name)",
                "Text(text = \"Hello \" + name)",
                "Modifier.semantics { contentDescription = \"Close\" }",
                "Modifier.semantics { this.contentDescription = \"Close\" }",
                "TextField(value = v, onValueChange = c, placeholder = { Text(\"Type\") })",
                "NavigationBarItem(label = { Text(\"Home\") })",
                "TopAppBar(title = { Text(\"Settings\") })",
                "Text(\"\${Text(\"inner\")}\")",
            ),
        )
    }

    @Test
    fun `KNOWN GAP a literal reached through a val or an expression is not seen`() {
        assertNoneHit(
            listOf(
                "val s = \"Hello\"\nText(s)",
                "Text(name + \" suffix\")",
                "Text(text = prefix + \"x\")",
                "Text(text = if (on) \"On\" else \"Off\")",
                "Text(if (on) \"On\" else \"Off\")",
                "Text(when (s) { 1 -> \"one\" else -> \"many\" })",
            ),
        )
    }

    @Test
    fun `KNOWN GAP a default parameter value is not seen`() {
        assertNoneHit(
            listOf(
                "fun Screen(title: String = \"Settings\") {}",
                "data class Row(val label: String = \"Name\")",
            ),
        )
    }

    @Test
    fun `AnnotatedString, buildAnnotatedString and buildString literals are caught`() {
        assertAllHit(
            listOf(
                "Text(AnnotatedString(\"Hello\"))",
                "Text(buildAnnotatedString { append(\"Hello\") })",
                "Text(buildAnnotatedString { withStyle(s) { append(\"Hello\") } })",
                "val t = buildAnnotatedString {\n    appendLine(\"Hello\")\n}",
                "Text(buildString { append(\"Hello\") })",
                "Text(text = AnnotatedString(\"Hello\"))",
                "ClickableText(AnnotatedString(\"Hello\"), onClick = c)",
            ),
        )
        assertNoneHit(listOf("Text(buildAnnotatedString { append(stringResource(R.string.hello)) })"))
    }

    @Test
    fun `other composables, positional contentDescription and other text parameters are caught`() {
        assertAllHit(
            listOf(
                "BasicText(\"Hello\")",
                "Icon(Icons.Default.Add, \"Add\")",
                "Icon(painterResource(R.drawable.add), \"Add\")",
                "Icon(imageVector = Icons.Default.Add, \"Add\")",
                "Image(painter, \"Logo\")",
                "TextField(value = v, onValueChange = c, placeholder = \"Type\")",
                "OutlinedTextField(supportingText = \"Hint\")",
                "Modifier.semantics { stateDescription = \"On\" }",
                "Modifier.clickable(onClickLabel = \"Open\", onClick = c)",
                "Modifier.combinedClickable(onLongClickLabel = \"More\", onClick = c)",
                "snackbarHostState.showSnackbar(\"Saved\")",
                "snackbarHostState.showSnackbar(message = \"Saved\", actionLabel = \"Undo\")",
            ),
        )
        assertNoneHit(listOf("Icon(Icons.Default.Add, null)", "Icon(icon, contentDescription = null)"))
    }

    @Test
    fun `a string holding a comment marker does not hide later code from the guard`() {
        // `//` inside a string is text, not the start of a line comment.
        assertAllHit(listOf("val sep = \"a//b\"; Text(\"Hello\")"))
        // `/*` inside a glob string is text, not the start of a block comment that runs to the next `*/`.
        assertAllHit(listOf("val g = \"**/*.kt\"\nText(\"Hello\")\n/** doc */"))
    }

    @Test
    fun `an animation label is a debug name and a user label is text`() {
        assertNoneHit(
            listOf(
                "val infinite = rememberInfiniteTransition(label = \"pulse\")",
                "val a by animateFloatAsState(\n    targetValue = if (on) 1f else 0f,\n" +
                    "    animationSpec = tween(300),\n    label = \"alpha\",\n)",
                "val t = updateTransition(state, label = \"state\")",
                "val c by animateValueAsState<Float>(x, typeConverter = c, label = \"v\")",
                "AnimatedContent(targetState = s, label = \"content\") { }",
            ),
        )
        assertAllHit(listOf("Field(label = \"Name\")", "Chip(onClick = c, label = \"Filter\", icon = tween(300))"))
    }

    @Test
    fun `legitimate code with the same words is not flagged`() {
        assertNoneHit(
            listOf(
                "Modifier.testTag(\"title\")",
                "Modifier.testTag(\"text\")",
                "const val TAG = \"Text\"",
                "logger.d(\"Text\", \"label\")",
                "stringResource(R.string.title)",
                "Text(stringResource(R.string.label), modifier = Modifier.testTag(\"greeting\"))",
                "intent.putExtra(\"title\", value)",
                "mapOf(\"title\" to \"x\", \"text\" to \"y\")",
                "if (title == \"x\") return",
                "if (label != \"x\") return",
                "val label = \"x\"",
                "private val title = \"x\"",
                "var text = \"x\"",
                "val label: String = \"x\"",
                "Row(subtitle = \"x\", titleText = \"y\", name = \"z\", description = \"w\")",
                "ContextText(\"x\")",
                "file.readText(Charsets.UTF_8)",
                "fun Text(text: String) {}",
                "Text(text = text, contentDescription = null)",
                "@SerialName(\"text\") val body: String",
                "fun showSnackbar(message: String)",
            ),
        )
    }

    @Test
    fun `a diagnostic string that ends in a parameter name and equals sign is not a literal argument`() {
        assertNoneHit(listOf("check(ok) { \"title = \" + title }", "error(\"text = \" + text)"))
    }

    @Test
    fun `a nested block comment or a raw string that quotes a call is not code`() {
        assertNoneHit(listOf("/* outer /* inner */ Text(\"x\") */", "val doc = \"\"\"Text(\"x\")\"\"\""))
    }

    @Test
    fun `a main, debug or package named test source is shipped and the test source sets are not`() {
        fun shipped(path: String) = UiStringRules.isShipped(File(androidRoot, path))
        assertTrue(shipped("app/src/main/kotlin/app/hudcompanion/test/Screen.kt"))
        assertTrue(shipped("app/src/debug/kotlin/a/B.kt"))
        assertTrue(shipped("app/src/release/kotlin/a/B.kt"))
        assertTrue(shipped("hud/src/main/kotlin/a/B.kt"))
        assertFalse(shipped("app/src/testFixtures/kotlin/a/B.kt"))
        assertFalse(shipped("app/src/testDebug/kotlin/a/B.kt"))
        assertFalse(shipped("app/src/androidTestDebug/kotlin/a/B.kt"))
        assertFalse(shipped("app/Loose.kt"))
    }

    @Test
    fun `a package directory named build is scanned and a module's build output is not`() {
        val root = Files.createTempDirectory("ui-guard").toFile()
        try {
            File(root, "app/build.gradle.kts").also { it.parentFile.mkdirs() }.writeText("")
            File(root, "app/src/main/kotlin/build/Package.kt").also { it.parentFile.mkdirs() }.writeText("")
            File(root, "app/src/main/kotlin/ui/Seen.kt").also { it.parentFile.mkdirs() }.writeText("")
            File(root, "app/build/generated/Output.kt").also { it.parentFile.mkdirs() }.writeText("")
            File(root, "app/.gradle/cache.bin").also { it.parentFile.mkdirs() }.writeText("")
            val seen = sourceFiles(root).map { it.relativeTo(root).invariantSeparatorsPath }.sorted().toList()
            assertEquals(
                listOf(
                    "app/build.gradle.kts",
                    "app/src/main/kotlin/build/Package.kt",
                    "app/src/main/kotlin/ui/Seen.kt",
                ),
                seen,
            )
        } finally {
            root.deleteRecursively()
        }
    }
}
