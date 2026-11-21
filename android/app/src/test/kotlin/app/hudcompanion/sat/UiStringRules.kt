// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.sat

import java.io.File

/**
 * T1.74: every phone UI string is a resource. Stock lint's HardcodedText reads XML, not Compose, so this source rule
 * rejects a string literal where Kotlin code hands text to the user: as the first argument of `Text(` / `BasicText(`,
 * `showSnackbar(` or `AnnotatedString(`, as the second of `Icon(` / `Image(`, as a named `text`, `title`, `label`,
 * `contentDescription`, `placeholder`, `supportingText`, `stateDescription`, `onClickLabel`, `onLongClickLabel` or
 * `actionLabel` argument or property, and as `append("...")` inside `buildAnnotatedString`; `buildString` in those
 * places too. The rules run on [maskKotlin] output, so comments and the text of other strings never match. The
 * `label` of an animation call (`rememberInfiniteTransition(label = "pulse")`) is a debug name, not text.
 *
 * It is a tripwire, not a parser. Known gaps: a literal that reaches the call through a `val` or an expression
 * (`val s = "x"; Text(s)`, `Text(a + "x")`, `Text(if (c) "a" else "b")`), a default parameter value
 * (`fun Screen(title: String = "x")`) and a literal after `stringResource(...)` in a concatenation. Layout and
 * `strings.xml` text is lint's job (`HardcodedText`, `SetTextI18n`; lint.xml).
 */
internal object UiStringRules {
    private const val QUOTE = """\x22"""
    private const val ARGUMENT = """(?:$QUOTE|AnnotatedString\s*\(\s*(?:text\s*=\s*)?$QUOTE|buildString\b)"""
    private const val NAMES =
        "text|label|title|contentDescription|placeholder|supportingText|stateDescription|" +
            "onClickLabel|onLongClickLabel|actionLabel"
    private const val CALL_ARGUMENT = """(?:\w+\s*=\s*)?[\w.]+(?:\((?:[^()]|\([^()]*\))*\))?"""
    private const val NAME_WINDOW = 80

    private val rules =
        listOf(
            Regex("""\b(?:Basic)?Text\s*\([\s(]*$ARGUMENT"""),
            Regex("""(?<!\bval )(?<!\bvar )\b(?:$NAMES)\s*=\s*[\s(]*$ARGUMENT"""),
            Regex("""\b(?:Icon|Image)\s*\(\s*$CALL_ARGUMENT\s*,\s*$QUOTE"""),
            Regex("""\bshowSnackbar\s*\(\s*(?:message\s*=\s*)?$QUOTE"""),
            Regex("""\bAnnotatedString\s*\(\s*(?:text\s*=\s*)?$QUOTE"""),
        )
    private val annotatedBlock = Regex("""\bbuildAnnotatedString\s*\{""")
    private val appendedLiteral = Regex("""\bappend(?:Line)?\s*\(\s*$QUOTE""")
    private val debugLabelCall =
        Regex(
            """(?:rememberInfiniteTransition|updateTransition|rememberTransition|AnimatedContent|""" +
                """AnimatedVisibility|Crossfade|animate\w*)""",
        )
    private val callName = Regex("""(\w+)\s*(?:<[^<>]*>)?\s*$""")

    /** Directories, relative to the android/ root, whose files are exempt: exact paths, never a directory name. */
    val exemptDirs =
        listOf(
            "third_party/g2-driver/src/main/kotlin/app/hudcompanion/g2driver", // vendored driver: protocol data
            "protocol/src/main/kotlin/app/hudcompanion/protocol/generated", // tools/codegen output
            "ui-tokens/src/main/kotlin/app/hudcompanion/uitokens/generated", // tools/codegen output
        )

    /** One entry per violation: its line number and that line of the original source. */
    fun literals(source: String): List<String> {
        val masked = maskKotlin(source)
        val lines = source.lines()
        val found =
            rules.flatMap { rule ->
                rule.findAll(masked).filterNot { isDebugLabel(masked, it) }.map { it.range.first }
            }
        return (found + annotatedAppends(masked))
            .distinct()
            .sorted()
            .map { at ->
                val line = masked.substring(0, at).count { it == '\n' }
                "line ${line + 1}: ${lines[line].trim()}"
            }
    }

    /** Offsets of `append("...")` calls inside the braces of each `buildAnnotatedString { ... }`. */
    private fun annotatedAppends(masked: String): List<Int> =
        annotatedBlock.findAll(masked).toList().flatMap { appendsIn(masked, it.range.last) }

    /** Offsets of `append("...")` calls inside the braces that open at [open]. */
    private fun appendsIn(
        text: String,
        open: Int,
    ): List<Int> {
        val body = text.substring(open, closingBrace(text, open))
        return appendedLiteral.findAll(body).map { open + it.range.first }.toList()
    }

    private fun closingBrace(
        text: String,
        open: Int,
    ): Int {
        var depth = 0
        for (index in open until text.length) {
            depth += braceDelta(text[index])
            if (depth == 0) return index
        }
        return text.length
    }

    private fun isDebugLabel(
        masked: String,
        match: MatchResult,
    ): Boolean {
        val open =
            enclosingOpenParen(masked, match.range.first).takeIf { match.value.startsWith("label") } ?: return false
        val name = callName.find(masked.substring(maxOf(0, open - NAME_WINDOW), open))?.groupValues?.get(1)
        return name != null && debugLabelCall.matchEntire(name) != null
    }

    /** Index of the `(` that encloses [at], or null at top level. */
    private fun enclosingOpenParen(
        text: String,
        at: Int,
    ): Int? {
        var depth = 0
        for (index in at - 1 downTo 0) {
            when (text[index]) {
                ')' -> depth++
                '(' -> if (depth == 0) return index else depth--
            }
        }
        return null
    }

    /** Shipped = not a test source set, not one of [exemptDirs]. */
    fun isShipped(
        file: File,
        root: File = androidRoot,
    ): Boolean {
        val path = file.relativeTo(root).invariantSeparatorsPath
        val parts = path.split("/")
        val sourceSet = parts.getOrNull(parts.indexOf("src") + 1) ?: return false
        return "src" in parts &&
            exemptDirs.none { path.startsWith("$it/") } &&
            !sourceSet.startsWith("test") &&
            !sourceSet.startsWith("androidTest")
    }
}
