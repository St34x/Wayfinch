// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.sat

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

/**
 * SEC S1 for the PD-07 page (T1.264b): the page and its views never build a book, a store or a module; the process's
 * one book comes from `TodoEntry`. A second book would re-save a wiped list after the revocation.
 */
class TodoPageOneBookRulesTest {
    private val root = androidRoot
    private val builds = Regex("""\b(TodoBook|TodoStore|TodoModule)\(""")

    private fun files(): Map<String, String> =
        listOf("ui/pages/TodoPage.kt", "ui/todo/TodoEditor.kt", "ui/todo/TodoRowView.kt").associateWith {
            File(root, "app/src/main/kotlin/app/hudcompanion/$it").readText()
        }

    @Test
    fun `the page and its views build no book, store or module and read the entry's book`() {
        val files = files()
        assertEquals(emptyMap<String, String>(), files.filterValues { builds.containsMatchIn(it) })
        assertTrue("TodoEntry" in files.getValue("ui/pages/TodoPage.kt"), "the page does not use the entry")
        assertTrue("opened.book" in files.getValue("ui/pages/TodoPage.kt"), "the page does not edit the entry's book")
    }

    @Test
    fun `a page that builds its own book is caught`() {
        val planted = files().getValue("ui/pages/TodoPage.kt").replace("opened.book", "TodoBook(store)")
        assertTrue(builds.containsMatchIn(planted), "planted negative passed")
    }

    @Test
    fun `no title is logged or sent anywhere from the page files`() {
        val logging = Regex("""\b(Log\.|AppLog|println|Timber|logger|putExtra)\b""")
        assertEquals(emptyMap<String, String>(), files().filterValues { logging.containsMatchIn(it) })
        assertTrue(logging.containsMatchIn("Log.d(\"todo\", item.title)"), "planted negative passed")
    }
}
