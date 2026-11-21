// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.sat

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

/**
 * QA of T1.74: the three lint severities must hold across the whole tree, not only in the root `lint.xml`. A module's
 * own `lint.xml`, a `lint {}` block in a build script, a `@SuppressLint` or a `tools:ignore` each switch a check off
 * without touching the file `UiStringRulesTest` reads. The matchers are run on planted negatives first.
 */
class LintSeverityBypassTest {
    private val guarded = setOf("HardcodedText", "SetTextI18n", "MissingTranslation")
    private val weakSeverities = setOf("ignore", "informational", "warning")

    /** What a lint.xml does to a guarded id (or to `all`) other than keeping it an error. */
    private fun weakened(xml: String): List<String> =
        parseXml(xml).all("issue").flatMap { issue ->
            val id = issue.getAttribute("id")
            val severity = issue.getAttribute("severity")
            val covered = id in guarded || id == "all"
            val reasons = mutableListOf<String>()
            if (id in guarded && severity != "error" && severity != "fatal") reasons += "$id is '$severity'"
            if (id == "all" && severity in weakSeverities) reasons += "all is '$severity'"
            if (covered && issue.getElementsByTagName("ignore").length > 0) reasons += "$id has <ignore>"
            reasons
        }

    private val buildScriptWeakeners =
        listOf(
            Regex("""abortOnError\s*=\s*false"""),
            Regex("""\bdisable\s*(\+=|\.add|\()"""),
            Regex("""\b(lintConfig|baseline)\s*="""),
            Regex("""\b(informational|warning|ignore)\s*(\+=|\.add)"""),
            Regex("""\bignoreWarnings\s*=\s*true"""),
            Regex("""\bcheckReleaseBuilds\s*=\s*false"""),
        )

    /** Its build script may set `baseline =` (upstream findings, UPSTREAM.md) if the baseline holds no guarded id. */
    private val vendoredDriver = "third_party/g2-driver"
    private val baselineRule = Regex("""\bbaseline\s*=""")

    private val ids = "HardcodedText|SetTextI18n|MissingTranslation|all"
    private val annotation = Regex("""(SuppressLint|Suppress)\s*\(\s*(\w+\s*=\s*)?[^)]*"($ids)"""")
    private val toolsIgnore = Regex("""tools:ignore\s*=\s*"[^"]*\b($ids)\b""")

    private fun suppresses(text: String) = annotation.containsMatchIn(text) || toolsIgnore.containsMatchIn(text)

    private fun weakensBuild(text: String) = buildScriptWeakeners.any { it.containsMatchIn(text) }

    private fun lintXml(vararg issues: String) = "<lint>" + issues.joinToString("") + "</lint>"

    private fun issue(
        id: String,
        severity: String? = null,
        inner: String = "",
    ): String {
        val attribute = if (severity == null) "" else " severity=\"$severity\""
        return "<issue id=\"$id\"$attribute>$inner</issue>"
    }

    @Test
    fun `a lint xml that downgrades or exempts a guarded check is reported`() {
        val plants =
            listOf(
                lintXml(issue("HardcodedText", "warning")),
                lintXml(issue("SetTextI18n", "ignore")),
                lintXml(issue("MissingTranslation")),
                lintXml(issue("all", "ignore")),
                lintXml(issue("HardcodedText", "error", "<ignore path=\"**/Foo.kt\" />")),
                lintXml(issue("HardcodedText", "error"), issue("HardcodedText", "ignore")),
            )
        plants.forEach { assertTrue(weakened(it).isNotEmpty(), "planted negative passed: $it") }
        val fine =
            listOf(
                lintXml(issue("HardcodedText", "error")),
                lintXml(issue("UnusedResources", "ignore"), issue("all", "error")),
            )
        fine.forEach { assertEquals(emptyList<String>(), weakened(it), "allowed lint.xml flagged: $it") }
    }

    @Test
    fun `no lint xml in the tree weakens HardcodedText, SetTextI18n or MissingTranslation`() {
        val files = sourceFiles().filter { it.name == "lint.xml" }.toList()
        assertTrue(files.any { it.parentFile == androidRoot }, "android/lint.xml is missing: ${files.map { it.path }}")
        val found = files.flatMap { f -> weakened(f.readText()).map { "${f.relativeTo(androidRoot)}: $it" } }
        assertEquals(emptyList<String>(), found)
    }

    @Test
    fun `a build script that switches lint off or points it at another config is reported`() {
        val plants =
            listOf(
                "android { lint { abortOnError = false } }",
                "android { lint { disable += \"HardcodedText\" } }",
                "android { lint { disable.add(\"SetTextI18n\") } }",
                "android { lint { lintConfig = file(\"other.xml\") } }",
                "android { lint { baseline = file(\"lint-baseline.xml\") } }",
                "android { lint { warning += \"MissingTranslation\" } }",
                "android { lint { ignoreWarnings = true } }",
                "android { lint { checkReleaseBuilds = false } }",
            )
        plants.forEach { assertTrue(weakensBuild(it), "planted negative passed: $it") }
        assertTrue(!weakensBuild("android { lint { warningsAsErrors = true } }"))
    }

    @Test
    fun `no build script of the tree weakens lint`() {
        val scripts = sourceFiles().filter { it.name.endsWith(".gradle.kts") }.toList()
        assertTrue(scripts.size > 3, "scan found no build scripts: ${scripts.size}")
        val found =
            scripts
                .filter { f ->
                    val exempt = f.relativeTo(androidRoot).invariantSeparatorsPath == "$vendoredDriver/build.gradle.kts"
                    weakensBuild(if (exempt) f.readText().replace(baselineRule, "") else f.readText())
                }.map { it.relativeTo(androidRoot).path }
        assertEquals(emptyList<String>(), found)
        val baseline = parseXml(File(androidRoot, "$vendoredDriver/lint-baseline.xml").readText()).all("issue")
        assertTrue(baseline.isNotEmpty(), "$vendoredDriver/lint-baseline.xml has no issue")
        assertEquals(emptySet<String>(), baseline.map { it.getAttribute("id") }.toSet() intersect guarded)
    }

    @Test
    fun `a suppression of a guarded lint check is reported`() {
        val plants =
            listOf(
                "@SuppressLint(\"SetTextI18n\") fun f() {}",
                "@SuppressLint(\"HardcodedText\")",
                "@Suppress(\"HardcodedText\") val x = 1",
                "@SuppressLint(value = [\"MissingTranslation\"])",
                "@SuppressLint(\"all\")",
                "<TextView tools:ignore=\"HardcodedText\" android:text=\"Hello\" />",
                "<string name=\"a\" tools:ignore=\"MissingTranslation\">x</string>",
                "<TextView tools:ignore=\"UnusedResources,SetTextI18n\" />",
            )
        plants.forEach { assertTrue(suppresses(it), "planted negative passed: $it") }
        val fine =
            listOf(
                "@SuppressLint(\"NewApi\")",
                "@Suppress(\"UnusedPrivateMember\") // reason",
                "tools:ignore=\"UnusedResources\"",
            )
        fine.forEach { assertTrue(!suppresses(it), "allowed text flagged: $it") }
    }

    @Test
    fun `no shipped source or resource of the tree suppresses a guarded lint check`() {
        val shippedSet = Regex("""/src/(?!test|androidTest)""")
        val files =
            sourceFiles()
                .filter { it.extension in setOf("kt", "java", "xml") && "third_party" !in it.path }
                .filter { shippedSet.containsMatchIn(it.relativeTo(androidRoot).invariantSeparatorsPath) }
                .toList()
        assertTrue(files.size > 5, "scan found no sources: ${files.size}")
        val found = files.filter { suppresses(it.readText()) }.map { it.relativeTo(androidRoot).path }
        assertEquals(emptyList<String>(), found)
    }
}
