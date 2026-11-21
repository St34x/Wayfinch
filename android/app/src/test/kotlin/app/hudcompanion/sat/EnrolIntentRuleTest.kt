// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.sat

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

/**
 * QA T1.23k, SAT-PL-41 by allow-list: the `SourceRulesTest` rule names six intent reads and misses the rest
 * (`getIntExtra`, `hasExtra`, `getBundleExtra`, `getParcelableExtra`, `action`, `type`, `categories`, an alias of
 * `intent`). Here the only way to touch the intent in the enrolment package is the member `data`.
 */
class EnrolIntentRuleTest {
    private val enrolDir = "app/src/main/kotlin/app/hudcompanion/enroll"
    private val blockComment = Regex("""/\*.*?\*/""", RegexOption.DOT_MATCHES_ALL)
    private val lineComment = Regex("""//[^\n]*""")
    private val intentUse =
        Regex("""\b(intent|getIntent|setIntent)\b(\s*\(\s*\))?(\s*[?!]{1,2}\s*\.|\s*\.)?\s*(\w+)?""")

    /** Every use of the activity's intent in [source] that is not the member `data`. */
    private fun intentUsesBesidesData(source: String): List<String> {
        val code = source.replace(blockComment, " ").replace(lineComment, " ")
        return intentUse
            .findAll(code)
            .filter { it.groupValues[3].isEmpty() || it.groupValues[4] != "data" }
            .map { it.value.trim() }
            .toList()
    }

    @Test
    fun `the enrolment package reads the intent through data and nothing else`() {
        val files = File(androidRoot, enrolDir).listFiles { f -> f.extension == "kt" }.orEmpty().toList()
        assertTrue(files.any { it.name == "EnrollActivity.kt" }, "scan found no sources")
        val found = files.flatMap { f -> intentUsesBesidesData(f.readText()).map { "${f.name}: $it" } }
        assertEquals(emptyList<String>(), found)
        assertTrue("intent.data" in File(androidRoot, "$enrolDir/EnrollActivity.kt").readText())
    }

    @Test
    fun `planted negative every other read of the intent is found`() {
        val reads =
            listOf(
                "intent.getIntExtra(\"x\", 0)",
                "intent.hasExtra(\"autoSend\")",
                "intent.getBundleExtra(\"b\")",
                "intent.getParcelableExtra<Parcelable>(\"p\")",
                "intent.action",
                "intent.type",
                "intent.categories",
                "val i = intent",
                "getIntent().getStringExtra(\"s\")",
                "intent?.getSerializableExtra(\"s\")",
            )
        for (read in reads) {
            val found = intentUsesBesidesData("fun f() {\n    val u = $read\n}")
            assertTrue(found.isNotEmpty(), "planted read passed: $read")
        }
        val clean = intentUsesBesidesData("val u = intent.data?.toString() // the intent extras\n")
        assertEquals(emptyList<String>(), clean)
    }
}
