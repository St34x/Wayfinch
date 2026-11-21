// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui.pages

import app.hudcompanion.sat.androidRoot
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

/** The Assistant and To-do empty states are the kit's one `KitEmptyState`: a heading and a grey line, nothing else. */
class EmptyStatesTest {
    private fun code(path: String): String {
        val raw = File(androidRoot, "app/src/main/kotlin/app/hudcompanion/ui/pages/$path").readText()
        return raw.replace(Regex("""/\*.*?\*/""", RegexOption.DOT_MATCHES_ALL), "").replace(Regex("""//[^\n]*"""), "")
    }

    private fun between(
        text: String,
        from: String,
        to: String,
    ) = text.substringAfter(from).substringBefore(to)

    private val assistantEmpty = between(code("AssistantViews.kt"), "fun empty(", "private fun notSent(")
    private val todoEmpty = between(code("TodoPage.kt"), "if (rows.isEmpty())", "val card = Card(")

    private fun word(
        file: String,
        key: String,
    ): String? {
        val xml = File(androidRoot, "app/src/main/res/values/$file").readText()
        return Regex("""<string name="$key">([^<]*)</string>""").find(xml)?.groupValues?.get(1)
    }

    @Test
    fun `both empty states are built by the one kit component`() {
        assertTrue(assistantEmpty.contains("KitEmptyState("))
        assertTrue(todoEmpty.contains("KitEmptyState(context, style, words)"))
        assertTrue(assistantEmpty.contains("KitEmptySpec(") && todoEmpty.contains("KitEmptySpec("))
    }

    @Test
    fun `neither empty state has a picture`() {
        listOf(assistantEmpty, todoEmpty).forEach {
            assertFalse(it.contains("AssistantGlyph") || it.contains("ImageView") || it.contains("Drawable"))
            assertFalse(it.contains("EMPTY_ICON_DP") || it.contains("glyph("))
        }
    }

    @Test
    fun `neither empty state has a button, no action is passed to the spec`() {
        listOf(assistantEmpty, todoEmpty).forEach {
            assertFalse(it.contains("KitAction") || it.contains("KitButton") || it.contains("action ="))
        }
        assertEquals(2, Regex("""context\.getString\(""").findAll(assistantEmpty).count(), "title and body only")
        assertEquals(2, Regex("""context\.getString\(""").findAll(todoEmpty).count(), "title and body only")
    }

    @Test
    fun `both empty states say a heading and a grey line from their string resources`() {
        assertEquals("Ask on your glasses or type here", word("strings_assistant.xml", "app_assistant_empty_title"))
        assertEquals("Answers stay on this phone.", word("strings_assistant.xml", "app_assistant_empty_body"))
        assertEquals("Nothing to do", word("strings_todo.xml", "app_todo_empty"))
        assertEquals("Add an item in the field above.", word("strings_todo.xml", "app_todo_empty_body"))
        assertNull(word("strings_assistant.xml", "app_assistant_empty"), "the one-line key is gone")
    }
}
